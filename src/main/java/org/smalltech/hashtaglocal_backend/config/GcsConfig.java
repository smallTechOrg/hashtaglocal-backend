package org.smalltech.hashtaglocal_backend.config;

import com.google.auth.ServiceAccountSigner;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ImpersonatedCredentials;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageOptions;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Google Cloud Storage client.
 *
 * <p>Credentials, in order:
 *
 * <ol>
 *   <li>A service-account key file, when one exists at {@code GOOGLE_APPLICATION_CREDENTIALS} (or
 *       {@code gcs.credentials.path}). On Cloud Run, {@code docker-entrypoint.sh} writes it from
 *       {@code GCS_KEY_JSON}. Kept for backwards compatibility; being phased out.
 *   <li>Otherwise Application Default Credentials: on Cloud Run, the service's runtime account (no
 *       key). URLs are then signed through the IAM {@code signBlob} API as that account, which
 *       needs {@code roles/iam.serviceAccountTokenCreator} on itself.
 * </ol>
 *
 * <p>{@code GCS_SIGNING_SERVICE_ACCOUNT} (optional) makes the ADC path impersonate that account,
 * e.g. locally, where ADC is a user login that cannot sign URLs. The caller needs {@code
 * roles/iam.serviceAccountTokenCreator} on it.
 */
@Configuration
public class GcsConfig {

  private static final Logger log = LoggerFactory.getLogger(GcsConfig.class);
  private static final String CLOUD_PLATFORM = "https://www.googleapis.com/auth/cloud-platform";

  @Value("${gcs.credentials.path:gcs-key.json}")
  private String credentialsPath;

  @Value("${gcs.project.id:}")
  private String projectId;

  @Value("${gcs.signing.service-account:}")
  private String signingServiceAccount;

  /** Supplies Application Default Credentials; a seam for tests. */
  @FunctionalInterface
  interface CredentialsSupplier {
    GoogleCredentials get() throws IOException;
  }

  @Bean
  public Storage storage() throws IOException {
    // GOOGLE_APPLICATION_CREDENTIALS, when set, names the key file.
    String envCredentials = System.getenv("GOOGLE_APPLICATION_CREDENTIALS");
    String keyPath =
        envCredentials != null && !envCredentials.isEmpty() ? envCredentials : credentialsPath;

    GoogleCredentials credentials =
        resolveCredentials(
            keyPath, GoogleCredentials::getApplicationDefault, signingServiceAccount);

    StorageOptions.Builder builder = StorageOptions.newBuilder().setCredentials(credentials);
    if (projectId != null && !projectId.isEmpty()) {
      builder.setProjectId(projectId);
    }
    return builder.build().getService();
  }

  /**
   * Picks the credentials: the key file when it exists, otherwise ADC (impersonating {@code
   * signingServiceAccount} when one is given).
   */
  static GoogleCredentials resolveCredentials(
      String keyPath, CredentialsSupplier adc, String signingServiceAccount) throws IOException {
    if (keyPath != null && !keyPath.isBlank() && Files.isRegularFile(Path.of(keyPath))) {
      log.info("GCS: using the service-account key file");
      try (InputStream in = Files.newInputStream(Path.of(keyPath))) {
        return GoogleCredentials.fromStream(in);
      }
    }

    GoogleCredentials credentials = adc.get();
    if (signingServiceAccount != null && !signingServiceAccount.isBlank()) {
      log.info(
          "GCS: using Application Default Credentials, impersonating {}", signingServiceAccount);
      return ImpersonatedCredentials.create(
          credentials, signingServiceAccount.trim(), null, List.of(CLOUD_PLATFORM), 3600);
    }
    if (credentials instanceof ServiceAccountSigner) {
      log.info("GCS: using Application Default Credentials (no key); URLs are signed through IAM");
    } else {
      log.warn(
          "GCS: Application Default Credentials cannot sign URLs (not a service account); set"
              + " GCS_SIGNING_SERVICE_ACCOUNT to sign as a service account");
    }
    return credentials;
  }
}
