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

  /** How long after a rotation the replaced refresh token is still accepted, in seconds. */
  private final long reuseGraceSeconds;

  public AuthRefreshService(
      UserAuthSessionRepository userAuthSessionRepository,
      TokenService tokenService,
      @Value("${auth.refresh-token.lock-timeout:5s}") Duration lockTimeout,
      @Value("${auth.refresh-token.reuse-grace:30s}") Duration reuseGrace) {
    // Zero would mean "wait forever" to Postgres.
    if (lockTimeout.isNegative() || lockTimeout.isZero()) {
      throw new IllegalArgumentException("auth.refresh-token.lock-timeout must be positive");
    }
    if (reuseGrace.isNegative()) {
      throw new IllegalArgumentException("auth.refresh-token.reuse-grace must not be negative");
    }
    this.userAuthSessionRepository = userAuthSessionRepository;
    this.tokenService = tokenService;
    this.lockTimeoutMillis = Long.toString(lockTimeout.toMillis());
    this.reuseGraceSeconds = reuseGrace.toSeconds();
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
    //
    // A token that is not the current one may be the one just replaced: see the grace check below.
    Optional<Long> sessionId = userAuthSessionRepository.findIdByRefreshToken(refreshToken);
    if (sessionId.isEmpty()) {
      sessionId = userAuthSessionRepository.findIdByPreviousRefreshToken(refreshToken);
    }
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

    if (!session.getIsActive()) {
      log.info("Refresh rejected: session is inactive");
      throw new InvalidRefreshTokenException("Session is inactive");
    }

    long currentEpochSeconds = tokenService.nowEpochSeconds();

    // The token may have been replaced: just now, by a refresh that held the lock while this one
    // waited, or a moment ago, by a refresh whose response the client never got (a dropped
    // connection, the app sent to the background). Within the grace period the replaced token is
    // answered like the current one, so both callers end up holding the stored pair; after it, the
    // token is dead. This is the rotation grace period identity providers use (Okta's defaults to
    // 30s).
    if (!refreshToken.equals(session.getRefreshToken())) {
      Long rotatedAt = session.getRefreshTokenRotatedAtTs();
      boolean replacedWithinGrace =
          refreshToken.equals(session.getPreviousRefreshToken())
              && rotatedAt != null
              && currentEpochSeconds - rotatedAt <= reuseGraceSeconds;
      if (!replacedWithinGrace) {
        log.info("Refresh rejected: refresh token was replaced | session id {}", session.getId());
        throw new InvalidRefreshTokenException("Invalid refresh token");
      }
      log.info(
          "Refresh with the token replaced {}s ago, answered with the current tokens | session id {}",
          currentEpochSeconds - rotatedAt,
          session.getId());
    }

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
      // Also the answer to a token replaced within the grace period: it gets the tokens the other
      // refresh issued, so both callers hold the same, stored pair.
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

    // The token being replaced stays usable for the grace period. Rotating from within the grace
    // period (the replaced token came back after the new access token expired) moves the current
    // token to previous, so whoever holds it is covered in turn.
    session.setPreviousRefreshToken(session.getRefreshToken());
    session.setRefreshTokenRotatedAtTs(currentEpochSeconds);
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
