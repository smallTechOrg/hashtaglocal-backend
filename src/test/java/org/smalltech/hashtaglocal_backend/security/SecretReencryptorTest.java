package org.smalltech.hashtaglocal_backend.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.AiProviderConfigEntity;
import org.smalltech.hashtaglocal_backend.security.SecretReencryptor.EncryptedColumn;
import org.smalltech.hashtaglocal_backend.security.SecretReencryptor.Result;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * Re-encryption against the test PostgreSQL (TEST_DB_*), in a schema of its own: the real {@code
 * ai_configs} table (from its migration) plus a fixture table with many encrypted rows.
 */
class SecretReencryptorTest {

  private static final String SCHEMA = "secret_reencrypt_test";
  private static final String SECRET = "sk-test-secret-value-1234";
  private static final String FIXTURE_CONTEXT = "fixture.secret";
  private static final EncryptedColumn FIXTURE =
      new EncryptedColumn("secret_fixture", "id", "secret", FIXTURE_CONTEXT);

  private final String oldKey = SecretCipherTest.randomKey();
  private final String newKey = SecretCipherTest.randomKey();
  private final SecretCipher oldCipher = new SecretCipher(oldKey);
  private final SecretCipher newCipher = new SecretCipher(newKey);
  private final SecretCipher rotating = new SecretCipher(newKey, oldKey);

  private SingleConnectionDataSource dataSource;
  private JdbcTemplate jdbc;

  @BeforeEach
  void setUp() throws SQLException {
    dataSource =
        new SingleConnectionDataSource(
            env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/hashtaglocaltest"),
            env("TEST_DB_USERNAME", "postgres"),
            env("TEST_DB_PASSWORD", ""),
            true);
    jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    jdbc.execute("CREATE SCHEMA " + SCHEMA);
    jdbc.execute("SET search_path TO " + SCHEMA);
    try (Connection c = dataSource.getConnection()) {
      ScriptUtils.executeSqlScript(c, new ClassPathResource("db/migration/V2__ai_configs.sql"));
    }
    jdbc.execute("CREATE TABLE secret_fixture (id BIGSERIAL PRIMARY KEY, secret TEXT)");
  }

  @AfterEach
  void tearDown() {
    jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    dataSource.destroy();
  }

  @Test
  void registryCoversTheAiConfigKeyColumn() {
    assertTrue(
        SecretReencryptor.COLUMNS.contains(
            new EncryptedColumn(
                "ai_configs",
                "id",
                "api_key_ciphertext",
                AiProviderConfigEntity.KEY_CIPHER_CONTEXT)));
  }

  @Test
  void reencryptsOldValuesLeavesTheRestAndIsIdempotent() {
    String aiContext = AiProviderConfigEntity.KEY_CIPHER_CONTEXT;
    jdbc.update(
        "INSERT INTO ai_configs (name, endpoint, model, api_key_ciphertext, api_key_last4,"
            + " is_active, created_by, updated_by) VALUES ('n', 'https://example.com/v1', 'm', ?,"
            + " '1234', true, 1, 1)",
        oldCipher.encrypt(SECRET, aiContext));
    jdbc.update(
        "INSERT INTO ai_configs (name, endpoint, model, api_key_ciphertext, is_active, created_by,"
            + " updated_by) VALUES ('old', 'https://example.com/v1', 'm', NULL, false, 1, 1)");

    long old1 = insertFixture(oldCipher.encrypt("one", FIXTURE_CONTEXT));
    long old2 = insertFixture(oldCipher.encrypt("two", FIXTURE_CONTEXT));
    long current = insertFixture(newCipher.encrypt("three", FIXTURE_CONTEXT));
    String foreign = new SecretCipher(SecretCipherTest.randomKey()).encrypt("x", FIXTURE_CONTEXT);
    long foreignId = insertFixture(foreign);
    long garbageId = insertFixture("v1:not-a-ciphertext");
    long nullId = insertFixture(null);
    String currentBefore = fixture(current);

    SecretReencryptor reencryptor = reencryptor(SecretReencryptor.COLUMNS.get(0), FIXTURE);
    List<Result> first = reencryptor.reencryptAll();

    assertEquals(new Result("ai_configs", "api_key_ciphertext", 1, 0, 0), first.get(0));
    assertEquals(new Result("secret_fixture", "secret", 2, 1, 2), first.get(1));
    assertEquals(
        SECRET,
        newCipher.decrypt(
            jdbc.queryForObject(
                "SELECT api_key_ciphertext FROM ai_configs WHERE is_active", String.class),
            aiContext));
    assertEquals("one", newCipher.decrypt(fixture(old1), FIXTURE_CONTEXT));
    assertEquals("two", newCipher.decrypt(fixture(old2), FIXTURE_CONTEXT));
    assertEquals(currentBefore, fixture(current));
    assertEquals(foreign, fixture(foreignId));
    assertEquals("v1:not-a-ciphertext", fixture(garbageId));
    assertNull(fixture(nullId));

    List<Result> second = reencryptor.reencryptAll();
    assertEquals(new Result("ai_configs", "api_key_ciphertext", 0, 1, 0), second.get(0));
    assertEquals(new Result("secret_fixture", "secret", 0, 3, 2), second.get(1));
  }

  @Test
  void aFailingTableIsSkippedAndTheOthersStillRun() {
    long id = insertFixture(oldCipher.encrypt("one", FIXTURE_CONTEXT));

    List<Result> results =
        reencryptor(new EncryptedColumn("no_such_table", "id", "secret", "x"), FIXTURE)
            .reencryptAll();

    assertEquals(List.of(new Result("secret_fixture", "secret", 1, 0, 0)), results);
    assertEquals("one", newCipher.decrypt(fixture(id), FIXTURE_CONTEXT));
  }

  @Test
  void doesNothingWithoutAPreviousKey() throws Exception {
    String stored = oldCipher.encrypt("one", FIXTURE_CONTEXT);
    long id = insertFixture(stored);

    new SecretReencryptor(
            newCipher, jdbc, new DataSourceTransactionManager(dataSource), List.of(FIXTURE))
        .run(null);

    assertEquals(stored, fixture(id));
    assertThrows(
        SecretCipher.SecretDecryptionException.class,
        () -> newCipher.decrypt(fixture(id), FIXTURE_CONTEXT));
  }

  private SecretReencryptor reencryptor(EncryptedColumn... columns) {
    return new SecretReencryptor(
        rotating,
        jdbc,
        new DataSourceTransactionManager(dataSource),
        new ArrayList<>(List.of(columns)));
  }

  private long insertFixture(String value) {
    Map<String, Object> row =
        jdbc.queryForMap("INSERT INTO secret_fixture (secret) VALUES (?) RETURNING id", value);
    return ((Number) row.get("id")).longValue();
  }

  private String fixture(long id) {
    return jdbc.queryForObject("SELECT secret FROM secret_fixture WHERE id = ?", String.class, id);
  }

  private static String env(String name, String fallback) {
    String v = System.getenv(name);
    return v == null || v.isBlank() ? fallback : v;
  }
}
