package org.smalltech.hashtaglocal_backend.service.impl;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.jackson2.JacksonFactory;
import jakarta.transaction.Transactional;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.UserAuthProviderEntity;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.event.UserSignedUpEvent;
import org.smalltech.hashtaglocal_backend.model.GoogleUserResponse;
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
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

@Slf4j
@Service
@Transactional
public class GoogleAuthService implements OAuthService {

  private static final String PROVIDER_TYPE = "google";
  private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
  private static final String USERINFO_URL = "https://www.googleapis.com/oauth2/v2/userinfo";

  @Value("${google.oauth.client-id}")
  private String clientId;

  @Value("${google.oauth.client-secret}")
  private String clientSecret;

  @Value("${google.oauth.redirect-uri}")
  private String redirectUri;

  private final UserRepository userRepository;
  private final UserAuthProviderRepository userAuthProviderRepository;
  private final UserAuthSessionRepository userAuthSessionRepository;
  private final TokenService tokenService;
  private final UsernameUtil usernameUtil;
  private final ApplicationEventPublisher eventPublisher;

  public GoogleAuthService(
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
    if (request.getAccessToken() != null && !request.getAccessToken().isBlank()) {
      return handleAccessToken(
          request.getAccessToken(),
          request.getNotificationToken(),
          request.getPlatform(),
          request.getDeviceId(),
          request.getAppVersion());
    }
    return handleAuthorizationCode(
        request.getCode(),
        request.getCodeVerifier(),
        request.getRedirectUri(),
        request.getNotificationToken(),
        request.getPlatform(),
        request.getDeviceId(),
        request.getAppVersion());
  }

  public AuthTokenResponseData handleAuthorizationCode(
      String code,
      String codeVerifier,
      String clientRedirectUri,
      String notificationToken,
      Platform platform,
      String deviceId,
      String appVersion) {

    log.debug("Exchanging a Google authorization code");

    String effectiveRedirectUri =
        (clientRedirectUri != null && !clientRedirectUri.isEmpty())
            ? clientRedirectUri
            : redirectUri;

    RestTemplate restTemplate = new RestTemplate();

    MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
    body.add("code", code);
    body.add("client_id", clientId);
    body.add("client_secret", clientSecret);
    body.add("redirect_uri", effectiveRedirectUri);
    body.add("grant_type", "authorization_code");

    if (codeVerifier != null && !codeVerifier.isEmpty()) {
      body.add("code_verifier", codeVerifier);
    }

    Map<String, Object> tokenResponse;
    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> response = restTemplate.postForObject(TOKEN_URL, body, Map.class);
      tokenResponse = response;
    } catch (HttpClientErrorException e) {
      // invalid_grant: the code expired, was already used, or does not match the redirect URI.
      // A client error, not a server failure; the response body is not logged (it can echo input).
      log.info("Google rejected the authorization code (HTTP {})", e.getStatusCode().value());
      throw new IllegalArgumentException(
          "Google sign-in code is invalid, expired or already used. Please sign in again.");
    }

    String idTokenString = tokenResponse.get("id_token").toString();

    log.debug("Google ID token received");

    GoogleIdToken.Payload payload = verifyIdToken(idTokenString);

    return loginOrSignup(
        payload.getSubject(),
        payload.getEmail(),
        Boolean.TRUE.equals(payload.getEmailVerified()),
        (String) payload.get("picture"),
        (String) payload.get("name"),
        notificationToken,
        platform,
        deviceId,
        appVersion);
  }

  public AuthTokenResponseData handleAccessToken(
      String accessToken,
      String notificationToken,
      Platform platform,
      String deviceId,
      String appVersion) {

    log.debug("Fetching Google user info");

    RestTemplate restTemplate = new RestTemplate();

    // The token goes in a header, not the URL, so it can never appear in an error message or log.
    HttpHeaders headers = new HttpHeaders();
    headers.setBearerAuth(accessToken);
    GoogleUserResponse googleUser;
    try {
      googleUser =
          restTemplate
              .exchange(
                  USERINFO_URL, HttpMethod.GET, new HttpEntity<>(headers), GoogleUserResponse.class)
              .getBody();
    } catch (HttpClientErrorException e) {
      log.info("Google rejected the access token (HTTP {})", e.getStatusCode().value());
      throw new IllegalArgumentException(
          "Google access token is invalid or expired. Please sign in again.");
    }
    if (googleUser == null || googleUser.getId() == null) {
      throw new IllegalArgumentException("Google did not return the user. Please sign in again.");
    }

    return loginOrSignup(
        googleUser.getId(),
        googleUser.getEmail(),
        Boolean.TRUE.equals(googleUser.getVerifiedEmail()),
        googleUser.getPicture(),
        googleUser.getName(),
        notificationToken,
        platform,
        deviceId,
        appVersion);
  }

  private AuthTokenResponseData loginOrSignup(
      String providerUserId,
      String email,
      boolean emailVerified,
      String picture,
      String name,
      String notificationToken,
      Platform platform,
      String deviceId,
      String appVersion) {

    Optional<UserAuthProviderEntity> existingProvider =
        userAuthProviderRepository.findByProviderTypeAndProviderUserId(
            PROVIDER_TYPE, providerUserId);

    UserEntity user;
    UserAuthProviderEntity provider;
    boolean isNewUser;

    if (existingProvider.isPresent()) {
      log.debug("Existing Google user");

      provider = existingProvider.get();
      user = provider.getUser();
      isNewUser = false;
    } else {
      log.info("Creating a new user from Google sign-in");

      String baseUsername =
          usernameUtil.normalizeUsername(
              name != null ? name : (email != null ? email.split("@")[0] : "google"));

      String uniqueUsername = usernameUtil.generateUniqueUsername(baseUsername);

      user =
          userRepository.save(
              UserEntity.builder()
                  .username(uniqueUsername)
                  .locale("en")
                  .profilePicture(picture)
                  .build());

      log.info("User saved | id {}", user.getId());

      provider =
          userAuthProviderRepository.save(
              UserAuthProviderEntity.builder()
                  .user(user)
                  .providerType(PROVIDER_TYPE)
                  .providerUserId(providerUserId)
                  .email(email)
                  .build());

      log.info("Google provider saved | id {}", provider.getId());
      isNewUser = true;
      if (emailVerified && email != null && !email.isBlank()) {
        eventPublisher.publishEvent(new UserSignedUpEvent(user.getId(), email));
      }
    }

    return createSession(
        user, provider, isNewUser, notificationToken, platform, deviceId, appVersion);
  }

  private static final int MAX_ACTIVE_SESSIONS = 10;

  private AuthTokenResponseData createSession(
      UserEntity user,
      UserAuthProviderEntity provider,
      boolean isNewUser,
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
        .isNewUser(isNewUser)
        .build();
  }

  private GoogleIdToken.Payload verifyIdToken(String idTokenString) {

    try {
      GoogleIdTokenVerifier verifier =
          new GoogleIdTokenVerifier.Builder(
                  new NetHttpTransport(), JacksonFactory.getDefaultInstance())
              .setAudience(Collections.singletonList(clientId))
              .build();

      GoogleIdToken idToken = verifier.verify(idTokenString);

      if (idToken == null) {
        throw new RuntimeException("Invalid ID token");
      }

      log.debug("ID token verified");

      return idToken.getPayload();

    } catch (Exception e) {
      throw new RuntimeException("ID token verification failed", e);
    }
  }
}
