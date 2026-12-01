package org.smalltech.hashtaglocal_backend.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;

/** A throwaway service-account key file, generated per test run. */
final class TestKeys {

  private TestKeys() {}

  static Path writeServiceAccountKey(Path dir) throws IOException, NoSuchAlgorithmException {
    KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
    gen.initialize(2048);
    String pem =
        "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder()
                .encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n";
    Path file = dir.resolve("key.json");
    new ObjectMapper()
        .writeValue(
            file.toFile(),
            Map.of(
                "type", "service_account",
                "project_id", "test",
                "private_key_id", "test",
                "private_key", pem,
                "client_email", "key@test.iam.gserviceaccount.com",
                "client_id", "1",
                "token_uri", "https://oauth2.googleapis.com/token"));
    return file;
  }
}
