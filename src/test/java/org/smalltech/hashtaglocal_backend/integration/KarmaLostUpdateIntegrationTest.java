package org.smalltech.hashtaglocal_backend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.KarmaService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * GET /account/profile loads the user, then awards daily login karma and the transaction saves the
 * row. If a correct quiz answer commits in between, the profile's save must not overwrite the quiz
 * karma with the value it read earlier. Real Postgres, real transactions.
 */
@SpringBootTest
@ActiveProfiles("test")
// The suite shares one create-drop database, and a test that dirties its context (e.g. the issue
// workflow tests) drops every table when it closes. A fresh context makes sure the schema exists.
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class KarmaLostUpdateIntegrationTest {

  @Autowired private KarmaService karmaService;
  @Autowired private UserRepository userRepository;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbc;

  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private Long userId;

  @BeforeEach
  void setUp() {
    String unique = "kl" + System.nanoTime();
    userId =
        userRepository.save(UserEntity.builder().username(unique).locale("en_US").build()).getId();
  }

  @AfterEach
  void tearDown() {
    executor.shutdownNow();
    jdbc.update("DELETE FROM karma_transactions WHERE user_id = ?", userId);
    jdbc.update("DELETE FROM users WHERE id = ?", userId);
  }

  @Test
  void quizKarmaCommittedDuringAProfileRequestIsNotOverwritten() throws Exception {
    CountDownLatch profileLoadedUser = new CountDownLatch(1);
    CountDownLatch quizCommitted = new CountDownLatch(1);

    // The profile request: loads the user, waits while the quiz commits, then awards daily login.
    Future<?> profile =
        executor.submit(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> {
                      UserEntity user = userRepository.findById(userId).orElseThrow();
                      profileLoadedUser.countDown();
                      try {
                        quizCommitted.await(10, TimeUnit.SECONDS);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                      karmaService.tryAwardDailyLoginKarma(user);
                    }));

    profileLoadedUser.await(10, TimeUnit.SECONDS);

    // The quiz request, the way BulletinService runs it: lock the user row, award, commit.
    transactionTemplate.executeWithoutResult(
        status -> {
          UserEntity user = userRepository.findByIdForUpdate(userId).orElseThrow();
          karmaService.tryAwardQuizKarma(user);
        });
    quizCommitted.countDown();
    profile.get(15, TimeUnit.SECONDS);

    Integer earned =
        jdbc.queryForObject("SELECT karma_earned FROM users WHERE id = ?", Integer.class, userId);
    // 1 daily login + 5 quiz. Before the fix the profile's save wrote its stale 1 over the 6.
    assertEquals(6, earned);
    Integer rows =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM karma_transactions WHERE user_id = ?", Integer.class, userId);
    assertEquals(2, rows);
  }
}
