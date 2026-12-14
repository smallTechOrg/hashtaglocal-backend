package org.smalltech.hashtaglocal_backend.service;

import jakarta.transaction.Transactional;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.exception.InvalidRefreshTokenException;
import org.smalltech.hashtaglocal_backend.model.TokenResponse;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.util.AppVersionUtil;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@Transactional
public class AuthRefreshService {

  private final UserAuthSessionRepository userAuthSessionRepository;
  private final TokenService tokenService;

  public AuthRefreshService(
      UserAuthSessionRepository userAuthSessionRepository, TokenService tokenService) {
    this.userAuthSessionRepository = userAuthSessionRepository;
    this.tokenService = tokenService;
  }

  public AuthTokenResponseData refreshTokens(
      String refreshToken, String notificationToken, String deviceId, String appVersion) {

    log.debug("Attempting to refresh tokens");

    Optional<UserAuthSessionEntity> sessionOpt =
        userAuthSessionRepository.findByRefreshToken(refreshToken);

    if (sessionOpt.isEmpty()) {
      log.info("Refresh rejected: refresh token not found");
      throw new InvalidRefreshTokenException("Invalid refresh token");
    }

    UserAuthSessionEntity session = sessionOpt.get();

    if (!session.getIsActive()) {
      log.info("Refresh rejected: session is inactive");
      throw new InvalidRefreshTokenException("Session is inactive");
    }

    long currentEpochSeconds = tokenService.nowEpochSeconds();

    Long refreshExpiry = session.getRefreshTokenExpiryTs();
    if (refreshExpiry == null || refreshExpiry < currentEpochSeconds) {
      log.info("Refresh rejected: refresh token expired");
      throw new InvalidRefreshTokenException("Refresh token has expired");
    }

    log.debug("Valid refresh token | session id {}", session.getId());

    // Always apply side-channel updates when provided, regardless of whether
    // auth tokens are rotated — keeps session metadata current.
    if (notificationToken != null) {
      session.setNotificationToken(notificationToken);
    }
    // Backfill device_id for sessions created before it was tracked (e.g. Google OAuth sessions).
    if (deviceId != null && session.getDeviceId() == null) {
      session.setDeviceId(deviceId);
    }
    // Keep the session's latest app version current. The session entity is managed in this
    // transaction, so the change is flushed on commit; only written when it actually changed.
    // Blank or oversized versions are ignored so metadata can never break a refresh.
    String cleanVersion = AppVersionUtil.sanitize(appVersion);
    if (cleanVersion != null && !cleanVersion.equals(session.getAppVersion())) {
      session.setAppVersion(cleanVersion);
    }

    Long accessExpiry = session.getAccessTokenExpiryTs();
    if (accessExpiry != null && accessExpiry > currentEpochSeconds) {
      log.debug("Access token still active, returning existing tokens");
      // Save only if we updated the notification token
      if (notificationToken != null) {
        userAuthSessionRepository.save(session);
      }
      return AuthTokenResponseData.builder()
          .accessToken(
              TokenResponse.builder()
                  .value(session.getAccessToken())
                  .expiry(session.getAccessTokenExpiryTs())
                  .build())
          .refreshToken(
              TokenResponse.builder()
                  .value(session.getRefreshToken())
                  .expiry(session.getRefreshTokenExpiryTs())
                  .build())
          .build();
    }

    String newAccessToken = tokenService.generateToken();
    String newRefreshToken = tokenService.generateToken();

    long newAccessTokenExpiry = tokenService.accessExpiryEpochSeconds();
    long newRefreshTokenExpiry = tokenService.refreshExpiryEpochSeconds();

    session.setAccessToken(newAccessToken);
    session.setAccessTokenExpiryTs(newAccessTokenExpiry);
    session.setRefreshToken(newRefreshToken);
    session.setRefreshTokenExpiryTs(newRefreshTokenExpiry);

    userAuthSessionRepository.save(session);

    log.info("Tokens refreshed | session id {}", session.getId());

    return AuthTokenResponseData.builder()
        .accessToken(
            TokenResponse.builder().value(newAccessToken).expiry(newAccessTokenExpiry).build())
        .refreshToken(
            TokenResponse.builder().value(newRefreshToken).expiry(newRefreshTokenExpiry).build())
        .build();
  }
}
