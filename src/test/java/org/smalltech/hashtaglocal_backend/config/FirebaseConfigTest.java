package org.smalltech.hashtaglocal_backend.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.auth.oauth2.ComputeEngineCredentials;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.firebase.FirebaseOptions;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FirebaseConfigTest {

  @TempDir Path dir;

  @Test
  void usesTheKeyFileWhenItExists() throws Exception {
    Path key = TestKeys.writeServiceAccountKey(dir);
    AtomicBoolean adcCalled = new AtomicBoolean();

    FirebaseConfig.CredentialsSupplier adc =
        () -> {
          adcCalled.set(true);
          return null;
        };

    Optional<GoogleCredentials> credentials =
        FirebaseConfig.resolveCredentials(key.toString(), "ignored-project", adc);
    assertInstanceOf(ServiceAccountCredentials.class, credentials.orElseThrow());
    // As before, the project comes from the key file, not from the setting.
    assertNull(FirebaseConfig.buildOptions(key.toString(), "other", adc).get().getProjectId());
    assertFalse(adcCalled.get());
  }

  @Test
  void usesAdcWithTheProjectIdWhenThereIsNoKeyFile() throws Exception {
    GoogleCredentials adc = ComputeEngineCredentials.create();

    String missing = dir.resolve("missing.json").toString();

    assertSame(
        adc, FirebaseConfig.resolveCredentials(missing, "my-project", () -> adc).orElseThrow());
    FirebaseOptions options =
        FirebaseConfig.buildOptions(missing, "my-project", () -> adc).orElseThrow();
    assertEquals("my-project", options.getProjectId());
  }

  @Test
  void isOffWithNeitherKeyFileNorProjectId() throws Exception {
    AtomicBoolean adcCalled = new AtomicBoolean();

    assertTrue(
        FirebaseConfig.buildOptions(
                dir.resolve("missing.json").toString(),
                "",
                () -> {
                  adcCalled.set(true);
                  return null;
                })
            .isEmpty());
    assertFalse(adcCalled.get());
  }
}
