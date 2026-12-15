package org.smalltech.hashtaglocal_backend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.UserAuthProviderEntity;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthProviderRepository;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.AuthRefreshService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Two refreshes of one session at the same moment (the app in the foreground and a notification
 * handler) must leave both callers holding the stored tokens. Before the session row was locked,
 * both rotated and the later save overwrote the earlier one, so one caller's next refresh was a 401
 * and a logout. Real Postgres, real transactions.
 */
@SpringBootTest(properties = "auth.refresh-token.lock-timeout=2s")
@ActiveProfiles("test")
class AuthRefreshConcurrencyIntegrationTest {

  @Autowired private AuthRefreshService authRefreshService;
  @Autowired private UserRepository userRepository;
  @Autowired private UserAuthProviderRepository providerRepository;
  @Autowired private UserAuthSessionRepository sessionRepository;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbc;

  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private String refreshToken;
  private Long sessionId;

  @BeforeEach
  void setUp() {
    String unique = "rc" + System.nanoTime();
    UserEntity user =
        userRepository.save(UserEntity.builder().username(unique).locale("en_US").build());
    UserAuthProviderEntity provider =
        providerRepository.save(
            UserAuthProviderEntity.builder()
                .user(user)
                .providerType("TEST")
                .providerUserId(unique)
                .email(unique + "@example.com")
                .build());
    long now = System.currentTimeMillis() / 1000;
    refreshToken = "r-" + unique;
    sessionId =
        sessionRepository
            .save(
                UserAuthSessionEntity.builder()
                    .user(user)
                    .userAuthProvider(provider)
                    .accessToken("a-" + unique)
                    .accessTokenExpiryTs(now - 60) // expired, so a refresh rotates
                    .refreshToken(refreshToken)
                    .refreshTokenExpiryTs(now + 3600)
                    .build())
            .getId();
  }

  @AfterEach
  void tearDown() {
    executor.shutdownNow();
  }

  @Test
  void aRefreshThatArrivesDuringAnotherGetsTheTokensTheOtherIssued() throws Exception {
    Future<AuthTokenResponseData> second =
        transactionTemplate.execute(
            tx -> {
              // The first refresh rotates the tokens; its transaction, and the row lock, stay
              // open until this callback returns.
              AuthTokenResponseData first =
                  authRefreshService.refreshTokens(refreshToken, null, null, null);
              assertNotEquals(refreshToken, first.getRefreshToken().getValue());

              // The second refresh sends the same old token. It finds the session (the rotation
              // is not committed yet) and must then wait for the lock.
              Future<AuthTokenResponseData> waiting =
                  executor.submit(
                      () -> authRefreshService.refreshTokens(refreshToken, null, null, null));
              assertTrue(waitUntilARefreshWaitsForTheLock(), "second refresh never blocked");
              assertFalse(waiting.isDone());

              tx.flush();
              return waiting;
            });

    AuthTokenResponseData secondResult = second.get(10, TimeUnit.SECONDS);
    UserAuthSessionEntity stored = sessionRepository.findById(sessionId).orElseThrow();

    // Both callers now hold the one stored pair: the second got what the first issued.
    assertEquals(stored.getRefreshToken(), secondResult.getRefreshToken().getValue());
    assertEquals(stored.getAccessToken(), secondResult.getAccessToken().getValue());
    assertNotEquals(refreshToken, stored.getRefreshToken());
  }

  @Test
  void theReplacedTokenComingBackAfterTheRotationGetsTheSameTokens() {
    // A retry after a lost response, or a second refresh that arrives just after the first one
    // committed: the staging test where three of five simultaneous refreshes were answered 401.
    AuthTokenResponseData first = authRefreshService.refreshTokens(refreshToken, null, null, null);
    AuthTokenResponseData again = authRefreshService.refreshTokens(refreshToken, null, null, null);

    assertEquals(first.getRefreshToken().getValue(), again.getRefreshToken().getValue());
    assertEquals(first.getAccessToken().getValue(), again.getAccessToken().getValue());
    // And the pair they hold keeps working.
    authRefreshService.refreshTokens(first.getRefreshToken().getValue(), null, null, null);
  }

  @Test
  void aRefreshThatCannotGetTheLockFailsAsAServerErrorNotA401() throws Exception {
    long started = System.currentTimeMillis();
    ExecutionException failure =
        transactionTemplate.execute(
            tx -> {
              // Hold the row lock for longer than the 2s lock timeout, as a stuck transaction
              // would.
              sessionRepository.findByIdForUpdate(sessionId).orElseThrow();
              Future<AuthTokenResponseData> waiting =
                  executor.submit(
                      () -> authRefreshService.refreshTokens(refreshToken, null, null, null));
              try {
                waiting.get(10, TimeUnit.SECONDS);
                return null;
              } catch (ExecutionException e) {
                return e;
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });

    // A 401 would log the user out; a DataAccessException is a 500, which keeps them signed in.
    assertInstanceOf(DataAccessException.class, failure.getCause());
    long waitedMillis = System.currentTimeMillis() - started;
    assertTrue(waitedMillis < 5_000, "waited " + waitedMillis + "ms, not ~2s");

    // Once the lock is released, the same token refreshes normally.
    AuthTokenResponseData later = authRefreshService.refreshTokens(refreshToken, null, null, null);
    assertNotEquals(refreshToken, later.getRefreshToken().getValue());
  }

  /**
   * Polls Postgres until another backend is blocked on a lock over user_auth_sessions. The poll
   * runs inside the open transaction, where Postgres keeps serving the pg_stat_activity snapshot it
   * took on the first read, so the snapshot is dropped before each read.
   */
  private boolean waitUntilARefreshWaitsForTheLock() {
    long deadline = System.currentTimeMillis() + 10_000;
    while (System.currentTimeMillis() < deadline) {
      jdbc.queryForObject("SELECT pg_stat_clear_snapshot()", Object.class);
      Integer waiting =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                  + "AND wait_event_type = 'Lock' AND query ILIKE '%user_auth_sessions%'",
              Integer.class);
      if (waiting != null && waiting > 0) {
        return true;
      }
      java.util.concurrent.locks.LockSupport.parkNanos(50_000_000L);
    }
    return false;
  }
}
