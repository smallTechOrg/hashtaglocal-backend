package org.smalltech.hashtaglocal_backend.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.google.auth.oauth2.ComputeEngineCredentials;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ImpersonatedCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.auth.oauth2.UserCredentials;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GcsConfigTest {

  @TempDir Path dir;

  @Test
  void usesTheKeyFileWhenItExistsAndDoesNotTouchAdc() throws Exception {
    Path key = TestKeys.writeServiceAccountKey(dir);
    AtomicBoolean adcCalled = new AtomicBoolean();

    GoogleCredentials c =
        GcsConfig.resolveCredentials(
            key.toString(),
            () -> {
              adcCalled.set(true);
              return null;
            },
            "");

    ServiceAccountCredentials sa = assertInstanceOf(ServiceAccountCredentials.class, c);
    assertEquals("key@test.iam.gserviceaccount.com", sa.getClientEmail());
    assertFalse(adcCalled.get());
  }

  @Test
  void fallsBackToAdcWhenTheKeyFileIsMissing() throws Exception {
    GoogleCredentials adc = ComputeEngineCredentials.create();

    assertSame(
        adc, GcsConfig.resolveCredentials(dir.resolve("missing.json").toString(), () -> adc, ""));
    assertSame(adc, GcsConfig.resolveCredentials("", () -> adc, null));
  }

  @Test
  void impersonatesTheSigningAccountWhenOneIsSet() throws Exception {
    GoogleCredentials user =
        UserCredentials.newBuilder()
            .setClientId("id")
            .setClientSecret("not-a-secret")
            .setRefreshToken("not-a-token")
            .build();

    GoogleCredentials c =
        GcsConfig.resolveCredentials(
            dir.resolve("missing.json").toString(),
            () -> user,
            "signer@test.iam.gserviceaccount.com");

    ImpersonatedCredentials imp = assertInstanceOf(ImpersonatedCredentials.class, c);
    assertEquals("signer@test.iam.gserviceaccount.com", imp.getAccount());
    assertSame(user, imp.getSourceCredentials());
  }
}
