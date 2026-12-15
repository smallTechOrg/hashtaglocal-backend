package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.exception.InvalidRefreshTokenException;
import org.smalltech.hashtaglocal_backend.model.TokenResponse;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;

@ExtendWith(MockitoExtension.class)
class AuthRefreshServiceTest {

  @Mock private UserAuthSessionRepository userAuthSessionRepository;

  @Mock private TokenService tokenService;

  private AuthRefreshService authRefreshService;

  private static final String REFRESH_TOKEN = "test-refresh-token";
  private static final String ACCESS_TOKEN = "test-access-token";
  private static final long SESSION_ID = 1L;
  private static final long CURRENT_TIME = 1000L;
  private static final long FUTURE_TIME = 2000L;
  private static final long PAST_TIME = 500L;

  @BeforeEach
  void setUp() {
    authRefreshService =
        new AuthRefreshService(
            userAuthSessionRepository,
            tokenService,
            Duration.ofSeconds(5),
            Duration.ofSeconds(GRACE_SECONDS));
  }

  private UserAuthSessionEntity createActiveSession(
      String accessToken, long accessTokenExpiry, String refreshToken, long refreshTokenExpiry) {
    UserAuthSessionEntity session = new UserAuthSessionEntity();
    session.setId(SESSION_ID);
    session.setAccessToken(accessToken);
    session.setAccessTokenExpiryTs(accessTokenExpiry);
    session.setRefreshToken(refreshToken);
    session.setRefreshTokenExpiryTs(refreshTokenExpiry);
    session.setIsActive(true);
    return session;
  }

  /** The token's session is found, then loaded under the lock. */
  private void stubLookup(UserAuthSessionEntity session) {
    when(userAuthSessionRepository.findIdByRefreshToken(REFRESH_TOKEN))
        .thenReturn(Optional.of(SESSION_ID));
    when(userAuthSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
  }

  @Test
  void testRefreshTokens_WithValidRefreshToken_AndExpiredAccessToken_ShouldGenerateNewTokens() {
    // Arrange
    UserAuthSessionEntity session =
        createActiveSession(
            ACCESS_TOKEN,
            PAST_TIME, // access token expired
            REFRESH_TOKEN,
            FUTURE_TIME); // refresh token valid

    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    String newAccessToken = "new-access-token";
    String newRefreshToken = "new-refresh-token";
    long newAccessTokenExpiry = 3000L;
    long newRefreshTokenExpiry = 4000L;

    when(tokenService.generateToken()).thenReturn(newAccessToken).thenReturn(newRefreshToken);
    when(tokenService.accessExpiryEpochSeconds()).thenReturn(newAccessTokenExpiry);
    when(tokenService.refreshExpiryEpochSeconds()).thenReturn(newRefreshTokenExpiry);

    // Act
    AuthTokenResponseData response =
        authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    // Assert
    assertNotNull(response);
    assertNotNull(response.getAccessToken());
    assertNotNull(response.getRefreshToken());

    TokenResponse accessTokenResponse = response.getAccessToken();
    TokenResponse refreshTokenResponse = response.getRefreshToken();

    assertEquals(newAccessToken, accessTokenResponse.getValue());
    assertEquals(newAccessTokenExpiry, accessTokenResponse.getExpiry());
    assertEquals(newRefreshToken, refreshTokenResponse.getValue());
    assertEquals(newRefreshTokenExpiry, refreshTokenResponse.getExpiry());

    verify(userAuthSessionRepository).findIdByRefreshToken(REFRESH_TOKEN);
    verify(userAuthSessionRepository).save(any(UserAuthSessionEntity.class));
    verify(tokenService, times(2)).generateToken();
    verify(tokenService).accessExpiryEpochSeconds();
    verify(tokenService).refreshExpiryEpochSeconds();
  }

  private UserAuthSessionEntity sessionWithActiveAccessToken() {
    UserAuthSessionEntity session =
        createActiveSession(ACCESS_TOKEN, FUTURE_TIME, REFRESH_TOKEN, FUTURE_TIME);
    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);
    return session;
  }

  @Test
  void testRefreshTokens_WithAppVersion_StoresItOnSession() {
    UserAuthSessionEntity session = sessionWithActiveAccessToken();

    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, "1.2.3");

    assertEquals("1.2.3", session.getAppVersion());
  }

  @Test
  void testRefreshTokens_WithNewerAppVersion_OverwritesOldOne() {
    UserAuthSessionEntity session = sessionWithActiveAccessToken();
    session.setAppVersion("1.0.0");

    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, "1.2.3");

    assertEquals("1.2.3", session.getAppVersion());
  }

  @Test
  void testRefreshTokens_WithBlankOrMissingAppVersion_KeepsExistingValue() {
    UserAuthSessionEntity session = sessionWithActiveAccessToken();
    session.setAppVersion("1.0.0");

    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);
    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, "   ");

    assertEquals("1.0.0", session.getAppVersion());
  }

  @Test
  void testRefreshTokens_WithOversizedAppVersion_IsIgnored() {
    UserAuthSessionEntity session = sessionWithActiveAccessToken();

    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, "9".repeat(51));

    assertNull(session.getAppVersion());
  }

  @Test
  void testRefreshTokens_WithValidRefreshToken_AndActiveAccessToken_ShouldReturnExistingTokens() {
    // Arrange
    UserAuthSessionEntity session =
        createActiveSession(
            ACCESS_TOKEN,
            FUTURE_TIME, // access token still active
            REFRESH_TOKEN,
            FUTURE_TIME); // refresh token valid

    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    // Act
    AuthTokenResponseData response =
        authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    // Assert
    assertNotNull(response);
    assertNotNull(response.getAccessToken());
    assertNotNull(response.getRefreshToken());

    TokenResponse accessTokenResponse = response.getAccessToken();
    TokenResponse refreshTokenResponse = response.getRefreshToken();

    // Should return existing tokens, not new ones
    assertEquals(ACCESS_TOKEN, accessTokenResponse.getValue());
    assertEquals(FUTURE_TIME, accessTokenResponse.getExpiry());
    assertEquals(REFRESH_TOKEN, refreshTokenResponse.getValue());
    assertEquals(FUTURE_TIME, refreshTokenResponse.getExpiry());

    // Database should NOT be called to save since tokens are still valid
    verify(userAuthSessionRepository).findIdByRefreshToken(REFRESH_TOKEN);
    verify(userAuthSessionRepository, never()).save(any(UserAuthSessionEntity.class));
    verify(tokenService, never()).generateToken();
  }

  @Test
  void testRefreshTokens_WithInvalidRefreshToken_ShouldThrowException() {
    // Arrange
    when(userAuthSessionRepository.findIdByRefreshToken(REFRESH_TOKEN))
        .thenReturn(Optional.empty());

    // Act & Assert
    InvalidRefreshTokenException exception =
        assertThrows(
            InvalidRefreshTokenException.class,
            () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
    assertEquals("Invalid refresh token", exception.getMessage());

    verify(userAuthSessionRepository).findIdByRefreshToken(REFRESH_TOKEN);
    verify(tokenService, never()).generateToken();
  }

  @Test
  void testRefreshTokens_WithExpiredRefreshToken_ShouldThrowException() {
    // Arrange
    UserAuthSessionEntity session =
        createActiveSession(
            ACCESS_TOKEN,
            PAST_TIME, // access token expired
            REFRESH_TOKEN,
            PAST_TIME); // refresh token also expired

    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    // Act & Assert
    InvalidRefreshTokenException exception =
        assertThrows(
            InvalidRefreshTokenException.class,
            () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
    assertEquals("Refresh token has expired", exception.getMessage());

    verify(userAuthSessionRepository).findIdByRefreshToken(REFRESH_TOKEN);
    verify(userAuthSessionRepository, never()).save(any(UserAuthSessionEntity.class));
  }

  @Test
  void testRefreshTokens_WithInactiveSession_ShouldThrowException() {
    // Arrange
    UserAuthSessionEntity session =
        createActiveSession(ACCESS_TOKEN, FUTURE_TIME, REFRESH_TOKEN, FUTURE_TIME);
    session.setIsActive(false); // session is inactive

    stubLookup(session);

    // Act & Assert
    InvalidRefreshTokenException exception =
        assertThrows(
            InvalidRefreshTokenException.class,
            () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
    assertEquals("Session is inactive", exception.getMessage());

    verify(userAuthSessionRepository).findIdByRefreshToken(REFRESH_TOKEN);
    verify(userAuthSessionRepository, never()).save(any(UserAuthSessionEntity.class));
  }

  @Test
  void testRefreshTokens_SessionValidationOrder_InactiveSessionBeforeRefreshTokenExpiry() {
    // Arrange - session is inactive but refresh token is also expired
    // This tests that inactive session is checked before refresh token expiry
    UserAuthSessionEntity session =
        createActiveSession(ACCESS_TOKEN, FUTURE_TIME, REFRESH_TOKEN, PAST_TIME); // refresh
    // token
    // expired
    session.setIsActive(false);

    stubLookup(session);

    // Act & Assert
    InvalidRefreshTokenException exception =
        assertThrows(
            InvalidRefreshTokenException.class,
            () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
    // Should fail on inactive session check before refresh token expiry check
    assertEquals("Session is inactive", exception.getMessage());

    verify(userAuthSessionRepository).findIdByRefreshToken(REFRESH_TOKEN);
  }

  @Test
  void testRefreshTokens_NewTokensNotCreatedWhenAccessTokenStillValid() {
    // Arrange
    UserAuthSessionEntity session =
        createActiveSession(
            ACCESS_TOKEN,
            FUTURE_TIME, // access token still active
            REFRESH_TOKEN,
            FUTURE_TIME);

    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    // Act
    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    // Assert
    // Verify that token generation methods were never called
    verify(tokenService, never()).generateToken();
    verify(tokenService, never()).accessExpiryEpochSeconds();
    verify(tokenService, never()).refreshExpiryEpochSeconds();
    // Verify that session was never saved (no new tokens to save)
    verify(userAuthSessionRepository, never()).save(any());
  }

  @Test
  void testRefreshTokens_UpdatesSessionWhenGeneratingNewTokens() {
    // Arrange
    UserAuthSessionEntity session =
        createActiveSession(
            ACCESS_TOKEN,
            PAST_TIME, // access token expired
            REFRESH_TOKEN,
            FUTURE_TIME);

    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    String newAccessToken = "new-access-token";
    String newRefreshToken = "new-refresh-token";
    long newAccessTokenExpiry = 3000L;
    long newRefreshTokenExpiry = 4000L;

    when(tokenService.generateToken()).thenReturn(newAccessToken).thenReturn(newRefreshToken);
    when(tokenService.accessExpiryEpochSeconds()).thenReturn(newAccessTokenExpiry);
    when(tokenService.refreshExpiryEpochSeconds()).thenReturn(newRefreshTokenExpiry);

    // Act
    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    // Assert
    verify(userAuthSessionRepository)
        .save(
            argThat(
                savedSession ->
                    savedSession.getAccessToken().equals(newAccessToken)
                        && savedSession.getAccessTokenExpiryTs() == newAccessTokenExpiry
                        && savedSession.getRefreshToken().equals(newRefreshToken)
                        && savedSession.getRefreshTokenExpiryTs() == newRefreshTokenExpiry));
  }

  private static final long GRACE_SECONDS = 30;

  /** A session whose refresh token REFRESH_TOKEN was replaced by "new-refresh" at rotatedAt. */
  private UserAuthSessionEntity sessionReplacedAt(long rotatedAt, long accessExpiry) {
    UserAuthSessionEntity session =
        createActiveSession("new-access", accessExpiry, "new-refresh", FUTURE_TIME);
    session.setPreviousRefreshToken(REFRESH_TOKEN);
    session.setRefreshTokenRotatedAtTs(rotatedAt);
    when(userAuthSessionRepository.findIdByRefreshToken(REFRESH_TOKEN))
        .thenReturn(Optional.empty());
    when(userAuthSessionRepository.findIdByPreviousRefreshToken(REFRESH_TOKEN))
        .thenReturn(Optional.of(SESSION_ID));
    when(userAuthSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);
    return session;
  }

  @Test
  void aTokenReplacedWithinTheGracePeriodGetsTheCurrentTokens() {
    // A refresh that waited for the lock, or a retry after a lost response.
    sessionReplacedAt(CURRENT_TIME - 5, FUTURE_TIME);

    AuthTokenResponseData response =
        authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    assertEquals("new-access", response.getAccessToken().getValue());
    assertEquals("new-refresh", response.getRefreshToken().getValue());
    verify(tokenService, never()).generateToken();
    verify(userAuthSessionRepository, never()).save(any());
  }

  @Test
  void aTokenReplacedRightAtTheEndOfTheGracePeriodIsStillAccepted() {
    sessionReplacedAt(CURRENT_TIME - GRACE_SECONDS, FUTURE_TIME);

    assertEquals(
        "new-refresh",
        authRefreshService
            .refreshTokens(REFRESH_TOKEN, null, null, null)
            .getRefreshToken()
            .getValue());
  }

  @Test
  void aTokenReplacedBeforeTheGracePeriodIsRejected() {
    sessionReplacedAt(CURRENT_TIME - GRACE_SECONDS - 1, FUTURE_TIME);

    assertThrows(
        InvalidRefreshTokenException.class,
        () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
    verify(tokenService, never()).generateToken();
  }

  @Test
  void aTokenReplacedWithinTheGracePeriodWhoseReplacementExpiredRotatesAgain() {
    UserAuthSessionEntity session = sessionReplacedAt(CURRENT_TIME - 5, PAST_TIME);
    when(tokenService.generateToken()).thenReturn("newer-access").thenReturn("newer-refresh");
    when(tokenService.accessExpiryEpochSeconds()).thenReturn(3000L);
    when(tokenService.refreshExpiryEpochSeconds()).thenReturn(4000L);

    AuthTokenResponseData response =
        authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    assertEquals("newer-refresh", response.getRefreshToken().getValue());
    // Whoever holds "new-refresh" is covered by the grace period in turn.
    assertEquals("new-refresh", session.getPreviousRefreshToken());
    assertEquals(CURRENT_TIME, session.getRefreshTokenRotatedAtTs());
  }

  @Test
  void aTokenThatIsNeitherCurrentNorTheReplacedOneIsRejected() {
    // Found as current, but replaced twice while this refresh waited for the lock.
    UserAuthSessionEntity session =
        createActiveSession("other-access", FUTURE_TIME, "other-refresh", FUTURE_TIME);
    session.setPreviousRefreshToken("middle-refresh");
    session.setRefreshTokenRotatedAtTs(CURRENT_TIME);
    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    assertThrows(
        InvalidRefreshTokenException.class,
        () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
  }

  @Test
  void aRotationKeepsTheReplacedTokenForTheGracePeriod() {
    UserAuthSessionEntity session =
        createActiveSession(ACCESS_TOKEN, PAST_TIME, REFRESH_TOKEN, FUTURE_TIME);
    stubLookup(session);
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);
    when(tokenService.generateToken()).thenReturn("new-access").thenReturn("new-refresh");
    when(tokenService.accessExpiryEpochSeconds()).thenReturn(3000L);
    when(tokenService.refreshExpiryEpochSeconds()).thenReturn(4000L);

    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    assertEquals("new-refresh", session.getRefreshToken());
    assertEquals(REFRESH_TOKEN, session.getPreviousRefreshToken());
    assertEquals(CURRENT_TIME, session.getRefreshTokenRotatedAtTs());
  }

  @Test
  void aZeroGracePeriodAcceptsTheReplacedTokenOnlyInTheSameSecond() {
    authRefreshService =
        new AuthRefreshService(
            userAuthSessionRepository, tokenService, Duration.ofSeconds(5), Duration.ZERO);
    sessionReplacedAt(CURRENT_TIME - 1, FUTURE_TIME);

    assertThrows(
        InvalidRefreshTokenException.class,
        () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
  }

  @Test
  void aNegativeGracePeriodIsRefusedAtStartup() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AuthRefreshService(
                userAuthSessionRepository,
                tokenService,
                Duration.ofSeconds(5),
                Duration.ofSeconds(-1)));
  }

  @Test
  void theLockWaitIsBoundedBeforeTheRowIsLocked() {
    stubLookup(createActiveSession(ACCESS_TOKEN, FUTURE_TIME, REFRESH_TOKEN, FUTURE_TIME));
    when(tokenService.nowEpochSeconds()).thenReturn(CURRENT_TIME);

    authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null);

    InOrder order = inOrder(userAuthSessionRepository);
    order.verify(userAuthSessionRepository).setLockTimeoutForTransaction("5000");
    order.verify(userAuthSessionRepository).findByIdForUpdate(SESSION_ID);
  }

  @Test
  void aZeroLockTimeoutIsRefusedAtStartup() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new AuthRefreshService(
                userAuthSessionRepository, tokenService, Duration.ZERO, Duration.ofSeconds(30)));
  }

  @Test
  void aSessionDeletedBeforeTheLockIsRejected() {
    when(userAuthSessionRepository.findIdByRefreshToken(REFRESH_TOKEN))
        .thenReturn(Optional.of(SESSION_ID));
    when(userAuthSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.empty());

    assertThrows(
        InvalidRefreshTokenException.class,
        () -> authRefreshService.refreshTokens(REFRESH_TOKEN, null, null, null));
  }
}
