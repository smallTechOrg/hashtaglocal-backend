package org.smalltech.hashtaglocal_backend.service.impl;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import jakarta.transaction.Transactional;
import java.net.URL;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.UserAuthProviderEntity;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.event.UserSignedUpEvent;
import org.smalltech.hashtaglocal_backend.model.Platform;
import org.smalltech.hashtaglocal_backend.model.TokenResponse;
import org.smalltech.hashtaglocal_backend.model.request.OAuthRequest;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthProviderRepository;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.OAuthService;
import org.smalltech.hashtaglocal_backend.service.TokenService;
import org.smalltech.hashtaglocal_backend.util.AppVersionUtil;
import org.smalltech.hashtaglocal_backend.util.UsernameUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@Transactional
public class AppleAuthService implements OAuthService {

  private static final String PROVIDER_TYPE = "apple";
  private static final String APPLE_JWKS_URL = "https://appleid.apple.com/auth/keys";
  private static final String APPLE_ISSUER = "https://appleid.apple.com";

  @Value("${apple.bundle-id}")
  private String bundleId;

  private final UserRepository userRepository;
  private final UserAuthProviderRepository userAuthProviderRepository;
  private final UserAuthSessionRepository userAuthSessionRepository;
  private final TokenService tokenService;
  private final UsernameUtil usernameUtil;
  private final ApplicationEventPublisher eventPublisher;

  public AppleAuthService(
      UserRepository userRepository,
      UserAuthProviderRepository userAuthProviderRepository,
      UserAuthSessionRepository userAuthSessionRepository,
      TokenService tokenService,
      UsernameUtil usernameUtil,
      ApplicationEventPublisher eventPublisher) {
    this.userRepository = userRepository;
    this.userAuthProviderRepository = userAuthProviderRepository;
    this.userAuthSessionRepository = userAuthSessionRepository;
    this.tokenService = tokenService;
    this.usernameUtil = usernameUtil;
    this.eventPublisher = eventPublisher;
  }

  @Override
  public String getProviderType() {
    return PROVIDER_TYPE;
  }

  @Override
  public AuthTokenResponseData authenticate(OAuthRequest request) {
    return handleIdentityToken(
        request.getIdentityToken(),
        request.getFullName(),
        request.getNotificationToken(),
        request.getPlatform(),
        request.getDeviceId(),
        request.getAppVersion());
  }

  public AuthTokenResponseData handleIdentityToken(
      String identityToken,
      String fullName,
      String notificationToken,
      Platform platform,
      String deviceId,
      String appVersion) {
    log.debug("Verifying Apple identity token");
    JWTClaimsSet claims = verifyIdentityToken(identityToken);
    String sub = claims.getSubject();
    String email = (String) claims.getClaim("email");
    // Apple sends email_verified as a boolean or as the text "true".
    boolean emailVerified = "true".equals(String.valueOf(claims.getClaim("email_verified")));
    return loginOrSignup(
        sub, email, emailVerified, fullName, notificationToken, platform, deviceId, appVersion);
  }

  private JWTClaimsSet verifyIdentityToken(String identityToken) {
    try {
      JWKSource<SecurityContext> keySource = new RemoteJWKSet<>(new URL(APPLE_JWKS_URL));
      ConfigurableJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
      processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keySource));

      JWTClaimsSet claims = processor.process(identityToken, null);

      if (!APPLE_ISSUER.equals(claims.getIssuer())) {
        throw new RuntimeException("Invalid Apple token issuer: " + claims.getIssuer());
      }
      if (!claims.getAudience().contains(bundleId)) {
        throw new RuntimeException(
            "Invalid Apple token audience: " + claims.getAudience() + ", expected: " + bundleId);
      }

      log.debug("Apple identity token verified");
      return claims;

    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new RuntimeException("Apple identity token verification failed", e);
    }
  }

  private AuthTokenResponseData loginOrSignup(
      String providerUserId,
      String email,
      boolean emailVerified,
      String fullName,
      String notificationToken,
      Platform platform,
      String deviceId,
      String appVersion) {

    Optional<UserAuthProviderEntity> existingProvider =
        userAuthProviderRepository.findByProviderTypeAndProviderUserId(
            PROVIDER_TYPE, providerUserId);

    UserEntity user;
    UserAuthProviderEntity provider;

    if (existingProvider.isPresent()) {
      log.debug("Existing Apple user");
      provider = existingProvider.get();
      user = provider.getUser();
    } else {
      log.info("Creating a new user from Apple sign-in");

      String baseUsername =
          usernameUtil.normalizeUsername(
              fullName != null ? fullName : (email != null ? email.split("@")[0] : "appleuser"));

      String uniqueUsername = usernameUtil.generateUniqueUsername(baseUsername);

      user =
          userRepository.save(UserEntity.builder().username(uniqueUsername).locale("en").build());

      log.info("User saved | id {}", user.getId());

      provider =
          userAuthProviderRepository.save(
              UserAuthProviderEntity.builder()
                  .user(user)
                  .providerType(PROVIDER_TYPE)
                  .providerUserId(providerUserId)
                  .email(email)
                  .build());

      log.info("Apple provider saved | id {}", provider.getId());
      if (emailVerified && email != null && !email.isBlank()) {
        eventPublisher.publishEvent(new UserSignedUpEvent(user.getId(), email));
      }
    }

    return createSession(user, provider, notificationToken, platform, deviceId, appVersion);
  }

  private static final int MAX_ACTIVE_SESSIONS = 10;

  private AuthTokenResponseData createSession(
      UserEntity user,
      UserAuthProviderEntity provider,
      String notificationToken,
      Platform platform,
      String deviceId,
      String appVersion) {

    // Enforce per-user session cap — deactivate oldest sessions if over the limit
    List<Long> activeIds =
        userAuthSessionRepository.findActiveSessionIdsByUserIdOrderByCreatedAsc(user.getId());
    if (activeIds.size() >= MAX_ACTIVE_SESSIONS) {
      List<Long> toDeactivate = activeIds.subList(0, activeIds.size() - MAX_ACTIVE_SESSIONS + 1);
      userAuthSessionRepository.deactivateByIds(toDeactivate);
    }

    String accessToken = tokenService.generateToken();
    String refreshToken = tokenService.generateToken();

    UserAuthSessionEntity session =
        userAuthSessionRepository.save(
            UserAuthSessionEntity.builder()
                .user(user)
                .userAuthProvider(provider)
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .accessTokenExpiryTs(tokenService.accessExpiryEpochSeconds())
                .refreshTokenExpiryTs(tokenService.refreshExpiryEpochSeconds())
                .notificationToken(notificationToken)
                .platform(platform)
                .deviceId(deviceId)
                .appVersion(AppVersionUtil.sanitize(appVersion))
                .isActive(true)
                .build());

    log.info("Session created | id {} | user id {}", session.getId(), user.getId());

    return AuthTokenResponseData.builder()
        .accessToken(
            TokenResponse.builder()
                .value(accessToken)
                .expiry(session.getAccessTokenExpiryTs())
                .build())
        .refreshToken(
            TokenResponse.builder()
                .value(refreshToken)
                .expiry(session.getRefreshTokenExpiryTs())
                .build())
        .build();
  }
}
