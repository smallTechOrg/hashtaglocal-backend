package org.smalltech.hashtaglocal_backend.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.smalltech.hashtaglocal_backend.entity.AiProviderConfigEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Finishes a rotation of {@code AI_CONFIG_ENCRYPTION_KEY}: when {@code
 * AI_CONFIG_ENCRYPTION_KEY_PREVIOUS} is set, re-encrypts at startup every stored value that is
 * still under the previous key so it is under the current key.
 *
 * <p>Idempotent: values already under the current key are left alone, so every instance and every
 * restart can run it. Each table is one transaction, and its rows are locked ({@code FOR UPDATE}),
 * so two instances starting together do not both rewrite a row. Values neither key decrypts are
 * left untouched and counted. Only counts are logged, never values.
 *
 * <p>{@link #COLUMNS} lists every column written with {@link SecretCipher}; a new encrypted column
 * must be added there.
 */
@Component
public class SecretReencryptor implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(SecretReencryptor.class);

  /** A text column holding {@link SecretCipher} output, bound to {@code context}. */
  public record EncryptedColumn(String table, String idColumn, String column, String context) {}

  /** Every column encrypted with {@link SecretCipher}. */
  public static final List<EncryptedColumn> COLUMNS =
      List.of(
          new EncryptedColumn(
              "ai_configs", "id", "api_key_ciphertext", AiProviderConfigEntity.KEY_CIPHER_CONTEXT));

  /** Outcome for one column. */
  public record Result(
      String table, String column, int reencrypted, int alreadyCurrent, int undecryptable) {}

  private final SecretCipher cipher;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final List<EncryptedColumn> columns;

  @Autowired
  public SecretReencryptor(
      SecretCipher cipher, JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
    this(cipher, jdbc, transactionManager, COLUMNS);
  }

  SecretReencryptor(
      SecretCipher cipher,
      JdbcTemplate jdbc,
      PlatformTransactionManager transactionManager,
      List<EncryptedColumn> columns) {
    this.cipher = cipher;
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(transactionManager);
    this.columns = columns;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!cipher.hasPreviousKey()) {
      return;
    }
    log.info(
        "AI_CONFIG_ENCRYPTION_KEY_PREVIOUS is set: re-encrypting stored secrets under the current"
            + " key");
    reencryptAll();
  }

  /** Re-encrypts every column; a failing table is rolled back and logged, the others still run. */
  public List<Result> reencryptAll() {
    List<Result> results = new ArrayList<>();
    for (EncryptedColumn c : columns) {
      try {
        Result r = tx.execute(status -> reencrypt(c));
        results.add(r);
        log.info(
            "Secret re-encryption {}.{}: re-encrypted={}, already current={}, undecryptable={}",
            r.table(),
            r.column(),
            r.reencrypted(),
            r.alreadyCurrent(),
            r.undecryptable());
        if (r.undecryptable() > 0) {
          log.warn(
              "{}.{}: {} value(s) could not be decrypted with either key and were left unchanged",
              c.table(),
              c.column(),
              r.undecryptable());
        }
      } catch (RuntimeException e) {
        // The exception type only: a driver message could quote a value.
        log.error(
            "Secret re-encryption of {}.{} failed and was rolled back: {}",
            c.table(),
            c.column(),
            e.getClass().getSimpleName());
      }
    }
    return results;
  }

  private Result reencrypt(EncryptedColumn c) {
    // Identifiers come from the fixed COLUMNS list, never from input.
    String select =
        "SELECT "
            + c.idColumn()
            + " AS id, "
            + c.column()
            + " AS value FROM "
            + c.table()
            + " WHERE "
            + c.column()
            + " IS NOT NULL AND "
            + c.column()
            + " <> '' ORDER BY "
            + c.idColumn()
            + " FOR UPDATE";
    String update =
        "UPDATE " + c.table() + " SET " + c.column() + " = ? WHERE " + c.idColumn() + " = ?";

    int reencrypted = 0;
    int current = 0;
    int undecryptable = 0;
    for (Map<String, Object> row : jdbc.queryForList(select)) {
      Object id = row.get("id");
      String value = (String) row.get("value");
      Optional<String> replaced;
      try {
        replaced = cipher.reencryptIfPrevious(value, c.context());
      } catch (SecretCipher.SecretDecryptionException e) {
        undecryptable++;
        continue;
      }
      if (replaced.isEmpty()) {
        current++;
        continue;
      }
      jdbc.update(update, replaced.get(), id);
      reencrypted++;
    }
    return new Result(c.table(), c.column(), reencrypted, current, undecryptable);
  }
}
