package org.smalltech.hashtaglocal_backend.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthProviderRepository;
import org.smalltech.hashtaglocal_backend.service.OAuthService;
import org.smalltech.hashtaglocal_backend.service.impl.AppleAuthService;
import org.smalltech.hashtaglocal_backend.service.impl.GoogleAuthService;
import org.smalltech.hashtaglocal_backend.service.mail0.Mail0Client;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;

/**
 * Signing up sends one welcome email, after the account is committed; signing in again sends none.
 * Real Postgres, real transactions; only mail0 is replaced.
 */
@SpringBootTest
@ActiveProfiles("test")
class WelcomeEmailIntegrationTest {

  @Autowired private GoogleAuthService google;
  @Autowired private AppleAuthService apple;
  @Autowired private UserAuthProviderRepository providers;
  @Autowired private TransactionTemplate transactionTemplate;
  @MockitoBean private Mail0Client mail0;

  private final String person = "welcome-" + System.nanoTime();

  @BeforeEach
  void setUp() {
    when(mail0.isConfigured()).thenReturn(true);
  }

  /** What each service does once Google or Apple has said who the person is. */
  private AuthTokenResponseData signIn(String provider, String email, boolean verified) {
    OAuthService service = "google".equals(provider) ? google : apple;
    Object target = AopTestUtils.getUltimateTargetObject(service);
    return transactionTemplate.execute(
        tx ->
            "google".equals(provider)
                ? ReflectionTestUtils.invokeMethod(
                    target,
                    "loginOrSignup",
                    person,
                    email,
                    verified,
                    "pic",
                    "Asha",
                    null,
                    null,
                    "device",
                    "1.0.0")
                : ReflectionTestUtils.invokeMethod(
                    target,
                    "loginOrSignup",
                    person,
                    email,
                    verified,
                    "Asha",
                    null,
                    null,
                    "device",
                    "1.0.0"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"google", "apple"})
  void onlySigningUpSendsAWelcomeEmail(String provider) {
    when(mail0.send(any(), anyString()))
        .thenAnswer(
            call -> {
              // Committed already: mail0 never hears of an account that was rolled back.
              assertTrue(
                  providers.findByProviderTypeAndProviderUserId(provider, person).isPresent());
              return "msg_1";
            });

    signIn(provider, person + "@example.com", true);
    signIn(provider, person + "@example.com", true);

    verify(mail0, times(1)).send(any(), anyString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"google", "apple"})
  void anUnverifiedAddressGetsNothing(String provider) {
    signIn(provider, person + "@example.com", false);
    verify(mail0, never()).send(any(), anyString());
  }

  @Test
  void aRolledBackSignUpGetsNothing() {
    transactionTemplate.executeWithoutResult(
        tx -> {
          signIn("google", person + "@example.com", true);
          tx.setRollbackOnly();
        });
    verify(mail0, never()).send(any(), anyString());
  }

  @Test
  void aFailingMail0DoesNotStopTheSignUp() {
    when(mail0.send(any(), anyString())).thenThrow(new ResourceAccessException("down"));

    AuthTokenResponseData tokens = signIn("google", person + "@example.com", true);

    assertTrue(tokens.isNewUser());
    assertTrue(providers.findByProviderTypeAndProviderUserId("google", person).isPresent());
  }
}
