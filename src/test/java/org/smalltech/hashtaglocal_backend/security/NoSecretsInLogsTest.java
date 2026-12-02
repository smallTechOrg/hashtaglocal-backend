package org.smalltech.hashtaglocal_backend.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.smalltech.hashtaglocal_backend.controller.AuthController;
import org.smalltech.hashtaglocal_backend.controller.ProfileController;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.Platform;
import org.smalltech.hashtaglocal_backend.model.TokenResponse;
import org.smalltech.hashtaglocal_backend.model.request.AuthRefreshRequest;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.resolver.OAuthServiceResolver;
import org.smalltech.hashtaglocal_backend.service.AuthRefreshService;
import org.smalltech.hashtaglocal_backend.service.GetProfileService;
import org.smalltech.hashtaglocal_backend.service.OAuthService;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

/** Sign-in and authenticated requests must never write tokens or codes to the logs (stdout). */
@ExtendWith(OutputCaptureExtension.class)
class NoSecretsInLogsTest {

  private static final String ACCESS_TOKEN = "secret-access-token-0123456789";
  private static final String CODE = "4/0secret-google-code-9876543210";
  private static final String GOOGLE_ACCESS_TOKEN = "ya29.secret-google-access-token";
  private static final String REFRESH_TOKEN = "secret-refresh-token-5555555555";

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  private static void assertNoSecrets(CapturedOutput output) {
    for (String secret : List.of(ACCESS_TOKEN, CODE, GOOGLE_ACCESS_TOKEN, REFRESH_TOKEN)) {
      assertFalse(output.getAll().contains(secret), "log output contains a secret");
    }
  }

  private static AuthTokenResponseData tokens() {
    return AuthTokenResponseData.builder()
        .accessToken(TokenResponse.builder().value(ACCESS_TOKEN).expiry(1L).build())
        .refreshToken(TokenResponse.builder().value(REFRESH_TOKEN).expiry(2L).build())
        .build();
  }

  @Test
  void bearerFilterDoesNotLogTheHeaderOrToken(CapturedOutput output) throws Exception {
    UserAuthSessionRepository repo = mock(UserAuthSessionRepository.class);
    UserEntity user = UserEntity.builder().id(7L).build();
    when(repo.findByAccessToken(ACCESS_TOKEN))
        .thenReturn(
            Optional.of(
                UserAuthSessionEntity.builder()
                    .user(user)
                    .isActive(true)
                    .accessTokenExpiryTs(Instant.now().getEpochSecond() + 600)
                    .build()));
    AccessTokenAuthFilter filter = new AccessTokenAuthFilter(repo);

    for (String token : List.of(ACCESS_TOKEN, ACCESS_TOKEN + "-unknown")) {
      MockHttpServletRequest request = new MockHttpServletRequest("GET", "/account/profile");
      request.addHeader("Authorization", "Bearer " + token);
      filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    }

    assertNoSecrets(output);
  }

  @Test
  void signInEndpointsDoNotLogCodesOrTokens(CapturedOutput output) {
    OAuthService google = mock(OAuthService.class);
    when(google.getProviderType()).thenReturn("google");
    when(google.authenticate(any())).thenReturn(tokens());
    AuthRefreshService refresh = mock(AuthRefreshService.class);
    when(refresh.refreshTokens(any(), any(), any(), any())).thenReturn(tokens());
    AuthController controller =
        new AuthController(
            refresh, new OAuthServiceResolver(List.of(google)), new AuthCodeExchangeGuard());

    controller.googleCallback(
        CODE, null, "https://local.smalltech.in/ops/auth/callback", Platform.WEB, "d", null);
    controller.googleCallback(
        CODE, null, "https://local.smalltech.in/ops/auth/callback", Platform.WEB, "d", null);
    controller.authenticateWithAccessToken(GOOGLE_ACCESS_TOKEN, Platform.ANDROID, "d", null);
    AuthRefreshRequest refreshRequest = new AuthRefreshRequest();
    refreshRequest.setRefreshToken(REFRESH_TOKEN);
    controller.refresh(refreshRequest);

    // The repeated code was served from the first exchange.
    verify(google, times(2)).authenticate(any());
    assertNoSecrets(output);
  }

  @Test
  void profileEndpointDoesNotLogTheAuthorizationHeader(CapturedOutput output) {
    GetProfileService profileService = mock(GetProfileService.class);
    when(profileService.getMyProfile(any(), any(), any())).thenReturn(Optional.empty());

    new ProfileController(profileService).getMyProfile("Bearer " + ACCESS_TOKEN, 18.5, 73.8);

    assertNoSecrets(output);
  }
}
