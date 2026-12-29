package org.smalltech.hashtaglocal_backend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.KarmaTransactionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionStatus;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionType;
import org.smalltech.hashtaglocal_backend.model.response.AdminKarmaTransactionPage;
import org.smalltech.hashtaglocal_backend.repository.KarmaTransactionRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.KarmaAdminService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * The ops karma log shows each row's username. Loading a page must not cost one extra query per
 * user: the number of SQL statements has to stay the same however many users are on the page.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@ActiveProfiles("test")
// The suite shares one create-drop database, and a test that dirties its context (e.g. the issue
// workflow tests) drops every table when it closes. A fresh context makes sure the schema exists.
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class KarmaAdminQueryCountIntegrationTest {

  private static final int USERS = 6;

  @Autowired private KarmaAdminService karmaAdminService;
  @Autowired private KarmaTransactionRepository karmaTransactionRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private EntityManagerFactory entityManagerFactory;
  @Autowired private JdbcTemplate jdbc;

  private final List<Long> userIds = new ArrayList<>();

  @BeforeEach
  void setUp() {
    String unique = "qc" + System.nanoTime();
    for (int i = 0; i < USERS; i++) {
      UserEntity user =
          userRepository.save(
              UserEntity.builder().username(unique + "_" + i).locale("en_US").build());
      userIds.add(user.getId());
      karmaTransactionRepository.save(
          KarmaTransactionEntity.builder()
              .userEntity(user)
              .points(1)
              .type(KarmaTransactionType.DAILY_LOGIN)
              .status(KarmaTransactionStatus.EARNED)
              .build());
    }
  }

  @AfterEach
  void tearDown() {
    for (Long id : userIds) {
      jdbc.update("DELETE FROM karma_transactions WHERE user_id = ?", id);
      jdbc.update("DELETE FROM users WHERE id = ?", id);
    }
  }

  @Test
  void loadingAPageDoesNotQueryOncePerUser() {
    Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    statistics.clear();

    AdminKarmaTransactionPage page = karmaAdminService.list(null, 0, 50);

    assertTrue(page.getItems().size() >= USERS);
    assertTrue(page.getItems().stream().allMatch(row -> row.getUsername() != null));
    // The page select (users joined in) plus at most a count: not one more query per user.
    assertTrue(
        statistics.getPrepareStatementCount() <= 2,
        "statements: "
            + statistics.getPrepareStatementCount()
            + " for "
            + page.getItems().size()
            + " rows");
  }

  @Test
  void theUserFilterReturnsThatUsersRowsWithTheUsernameInOneQuery() {
    Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    statistics.clear();

    AdminKarmaTransactionPage page = karmaAdminService.list(userIds.get(0), 0, 50);

    assertEquals(1, page.getItems().size());
    assertEquals(userIds.get(0), page.getItems().get(0).getUserId());
    assertTrue(page.getItems().get(0).getUsername() != null);
    assertTrue(statistics.getPrepareStatementCount() <= 2);
  }
}
