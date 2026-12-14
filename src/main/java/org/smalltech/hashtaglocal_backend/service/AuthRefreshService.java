package org.smalltech.hashtaglocal_backend.service;

import jakarta.transaction.Transactional;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.exception.InvalidRefreshTokenException;
import org.smalltech.hashtaglocal_backend.model.TokenResponse;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.util.AppVersionUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@Transactional
public class AuthRefreshService {

  private final UserAuthSessionRepository userAuthSessionRepository;
  private final TokenService tokenService;

  /** Postgres lock_timeout, in milliseconds, for waiting on the session row lock. */
  private final String lockTimeoutMillis;

  public AuthRefreshService(
      UserAuthSessionRepository userAuthSessionRepository,
      TokenService tokenService,
      @Value("${auth.refresh-token.lock-timeout:5s}") Duration lockTimeout) {
    // Zero would mean "wait forever" to Postgres.
    if (lockTimeout.isNegative() || lockTimeout.isZero()) {
      throw new IllegalArgumentException("auth.refresh-token.lock-timeout must be positive");
    }
    this.userAuthSessionRepository = userAuthSessionRepository;
    this.tokenService = tokenService;
    this.lockTimeoutMillis = Long.toString(lockTimeout.toMillis());
  }

  public AuthTokenResponseData refreshTokens(
      String refreshToken, String notificationToken, String deviceId, String appVersion) {

    log.debug("Attempting to refresh tokens");

    // Two refreshes of one session can arrive together (the app in the foreground and a
    // notification handler). Unlocked, both would rotate and the later save would overwrite the
    // earlier one, leaving that caller with a refresh token that no longer exists: its next
    // refresh would be a 401 and a logout. So the session row is locked for this transaction.
    //
    // Only the id is read before the lock: loading the entity first would put it in the
    // persistence context, and the locked query would hand back that stale copy instead of what
    // the other refresh committed. Nor is the lock taken by refresh token: once the other refresh
    // commits, the row no longer matches the old token and the waiting query would find nothing.
    Optional<Long> sessionId = userAuthSessionRepository.findIdByRefreshToken(refreshToken);
    if (sessionId.isEmpty()) {
      log.info("Refresh rejected: refresh token not found");
      throw new InvalidRefreshTokenException("Invalid refresh token");
    }

    // Bound the wait. If the row stays locked longer (a stuck transaction), Postgres aborts the
    // query; that surfaces as a 500, which the app answers by keeping the user signed in and
    // trying again later. The setting lasts for this transaction only, so it never stays on the
    // pooled connection.
    userAuthSessionRepository.setLockTimeoutForTransaction(lockTimeoutMillis);
    Optional<UserAuthSessionEntity> sessionOpt =
        userAuthSessionRepository.findByIdForUpdate(sessionId.get());
    if (sessionOpt.isEmpty()) {
      log.info("Refresh rejected: session was deleted");
      throw new InvalidRefreshTokenException("Invalid refresh token");
    }

    UserAuthSessionEntity session = sessionOpt.get();
    // A different refresh token here means a refresh of this session committed while this one
    // waited for the lock.
    boolean rotatedMeanwhile = !refreshToken.equals(session.getRefreshToken());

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
      // Also the answer to a refresh that waited for the lock: it gets the tokens the other
      // refresh just issued, so both callers hold the same, stored pair.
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

    if (rotatedMeanwhile) {
      // The token this caller sent was replaced and the replacement's access token has expired
      // too: an old token, not a race.
      log.info("Refresh rejected: refresh token was rotated");
      throw new InvalidRefreshTokenException("Invalid refresh token");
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
