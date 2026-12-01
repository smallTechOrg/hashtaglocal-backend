package org.smalltech.hashtaglocal_backend.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.Nullable;

/**
 * Firebase Admin SDK, used only for Cloud Messaging (push notifications).
 *
 * <p>Credentials, in order:
 *
 * <ol>
 *   <li>A service-account key file at {@code FIREBASE_CREDENTIALS_PATH}, when it exists. On Cloud
 *       Run, {@code docker-entrypoint.sh} writes it from {@code FIREBASE_KEY_JSON}. Kept for
 *       backwards compatibility; being phased out.
 *   <li>Otherwise Application Default Credentials (on Cloud Run, the runtime account; no key) with
 *       {@code firebase.project-id} ({@code FIREBASE_PROJECT_ID}, default {@code GCS_PROJECT_ID}).
 *       The account needs permission {@code cloudmessaging.messages.create} in that project.
 *   <li>Neither: push notifications are off, as before.
 * </ol>
 *
 * <p>The app does not mint Firebase custom tokens, so no signing (service account id) is needed.
 */
@Configuration
public class FirebaseConfig {

  private static final Logger log = LoggerFactory.getLogger(FirebaseConfig.class);

  @Value("${firebase.credentials.path:firebase-key.json}")
  private String credentialsPath;

  @Value("${firebase.project-id:}")
  private String projectId;

  /** Supplies Application Default Credentials; a seam for tests. */
  @FunctionalInterface
  interface CredentialsSupplier {
    GoogleCredentials get() throws IOException;
  }

  @Bean
  @Nullable
  public FirebaseMessaging firebaseMessaging() {
    try {
      if (FirebaseApp.getApps().isEmpty()) {
        Optional<FirebaseOptions> options =
            buildOptions(credentialsPath, projectId, GoogleCredentials::getApplicationDefault);
        if (options.isEmpty()) {
          log.warn(
              "Firebase credentials not found at '{}' and no Firebase project id"
                  + " (FIREBASE_PROJECT_ID / GCS_PROJECT_ID) for keyless mode; FCM push"
                  + " notifications disabled",
              credentialsPath);
          return null;
        }
        FirebaseApp.initializeApp(options.get());
      }
      return FirebaseMessaging.getInstance();
    } catch (IOException | RuntimeException e) {
      log.warn(
          "Failed to initialize Firebase; FCM push notifications disabled: {}", e.getMessage());
      return null;
    }
  }

  /**
   * Options from the key file when it exists, otherwise from ADC when a project id is set,
   * otherwise empty (push notifications off).
   */
  static Optional<FirebaseOptions> buildOptions(
      String keyPath, String projectId, CredentialsSupplier adc) throws IOException {
    Optional<GoogleCredentials> credentials = resolveCredentials(keyPath, projectId, adc);
    if (credentials.isEmpty()) {
      return Optional.empty();
    }
    FirebaseOptions.Builder builder = FirebaseOptions.builder().setCredentials(credentials.get());
    if (!isKeyFile(keyPath) && projectId != null && !projectId.isBlank()) {
      builder.setProjectId(projectId.trim());
    }
    return Optional.of(builder.build());
  }

  /** The key file's credentials when it exists, ADC when a project id is set, otherwise empty. */
  static Optional<GoogleCredentials> resolveCredentials(
      String keyPath, String projectId, CredentialsSupplier adc) throws IOException {
    if (isKeyFile(keyPath)) {
      log.info("Firebase: using the service-account key file");
      try (InputStream in = Files.newInputStream(Path.of(keyPath))) {
        return Optional.of(GoogleCredentials.fromStream(in));
      }
    }
    if (projectId == null || projectId.isBlank()) {
      return Optional.empty();
    }
    log.info(
        "Firebase: using Application Default Credentials (no key) for project {}",
        projectId.trim());
    return Optional.of(adc.get());
  }

  private static boolean isKeyFile(String keyPath) {
    return keyPath != null && !keyPath.isBlank() && Files.isRegularFile(Path.of(keyPath));
  }
}
