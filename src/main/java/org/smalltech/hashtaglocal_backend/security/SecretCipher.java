package org.smalltech.hashtaglocal_backend.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.smalltech.hashtaglocal_backend.service.ai.AiConfigProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM encryption for secrets stored in the database (AI provider API keys).
 *
 * <p>The master key comes only from {@code AI_CONFIG_ENCRYPTION_KEY} (base64, 32 bytes), never from
 * the database or source. Output is {@code v1:<base64(nonce || ciphertext+tag)>}; the version
 * prefix leaves room for a format change. A fresh 12-byte random nonce is used per encryption, and
 * {@code context} is bound as associated data so a ciphertext cannot be moved to another column.
 *
 * <p><b>Key rotation.</b> {@code AI_CONFIG_ENCRYPTION_KEY_PREVIOUS} (optional) holds the key being
 * retired. Encryption always uses the current key; decryption tries the current key, then the
 * previous one. While the previous key is set, {@link SecretReencryptor} re-encrypts every stored
 * value under the current key at startup, after which the previous key can be removed.
 */
@Component
public class SecretCipher {

  private static final String VERSION = "v1";
  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final int KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;

  private static final String CURRENT_NAME = "AI_CONFIG_ENCRYPTION_KEY";
  private static final String PREVIOUS_NAME = "AI_CONFIG_ENCRYPTION_KEY_PREVIOUS";

  private final SecretKey key;
  private final SecretKey previousKey;
  private final SecureRandom random = new SecureRandom();

  @Autowired
  public SecretCipher(AiConfigProperties properties) {
    this(properties.getEncryptionKey(), properties.getEncryptionKeyPrevious());
  }

  /**
   * @param base64Key base64 of 32 random bytes; null or blank leaves the cipher unconfigured
   * @throws IllegalStateException when the key is set but malformed, so a bad secret fails startup
   *     instead of failing later
   */
  public SecretCipher(String base64Key) {
    this(base64Key, null);
  }

  /**
   * @param base64Key the current key (encrypts and decrypts)
   * @param base64PreviousKey the key being retired (decrypts only); null or blank when not rotating
   * @throws IllegalStateException when a key is malformed, or a previous key is set without a
   *     current one
   */
  public SecretCipher(String base64Key, String base64PreviousKey) {
    this.key = parseKey(base64Key, CURRENT_NAME);
    this.previousKey = parseKey(base64PreviousKey, PREVIOUS_NAME);
    if (previousKey != null && key == null) {
      throw new IllegalStateException(PREVIOUS_NAME + " is set but " + CURRENT_NAME + " is not");
    }
  }

  private static SecretKey parseKey(String base64Key, String name) {
    if (base64Key == null || base64Key.isBlank()) {
      return null;
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(base64Key.trim());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException(name + " is not valid base64");
    }
    if (bytes.length != KEY_BYTES) {
      throw new IllegalStateException(
          name + " must decode to " + KEY_BYTES + " bytes, got " + bytes.length);
    }
    return new SecretKeySpec(bytes, "AES");
  }

  /** True when a master key is set. */
  public boolean isConfigured() {
    return key != null;
  }

  /** True when a previous key is set, i.e. a rotation is in progress. */
  public boolean hasPreviousKey() {
    return previousKey != null;
  }

  public String encrypt(String plaintext, String context) {
    requireKey();
    try {
      byte[] nonce = new byte[NONCE_BYTES];
      random.nextBytes(nonce);
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
      byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
      byte[] out = ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
      return VERSION + ":" + Base64.getEncoder().encodeToString(out);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Encryption failed", e);
    }
  }

  /**
   * @throws SecretDecryptionException when the value was tampered with, was encrypted under another
   *     master key, or is malformed
   */
  public String decrypt(String stored, String context) {
    requireKey();
    try {
      return decryptWith(key, stored, context);
    } catch (SecretDecryptionException e) {
      if (previousKey == null) {
        throw e;
      }
      return decryptWith(previousKey, stored, context);
    }
  }

  /**
   * Re-encrypts a value that is still under the previous key.
   *
   * @return the value encrypted under the current key, or empty when it already is (so running it
   *     again changes nothing)
   * @throws SecretDecryptionException when neither key decrypts it
   */
  public Optional<String> reencryptIfPrevious(String stored, String context) {
    requireKey();
    try {
      decryptWith(key, stored, context);
      return Optional.empty();
    } catch (SecretDecryptionException e) {
      if (previousKey == null) {
        throw e;
      }
    }
    return Optional.of(encrypt(decryptWith(previousKey, stored, context), context));
  }

  private static String decryptWith(SecretKey k, String stored, String context) {
    if (stored == null || !stored.startsWith(VERSION + ":")) {
      throw new SecretDecryptionException("Unknown ciphertext format");
    }
    try {
      byte[] in = Base64.getDecoder().decode(stored.substring(VERSION.length() + 1));
      if (in.length <= NONCE_BYTES) {
        throw new SecretDecryptionException("Ciphertext too short");
      }
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, in, 0, NONCE_BYTES));
      cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
      byte[] plain = cipher.doFinal(in, NONCE_BYTES, in.length - NONCE_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException | GeneralSecurityException e) {
      // Never include the ciphertext or key material in the message.
      throw new SecretDecryptionException("Stored secret could not be decrypted");
    }
  }

  private void requireKey() {
    if (key == null) {
      throw new IllegalStateException(CURRENT_NAME + " is not set");
    }
  }

  /** A stored secret could not be decrypted. Carries no secret material. */
  public static class SecretDecryptionException extends RuntimeException {
    public SecretDecryptionException(String message) {
      super(message);
    }
  }
}
