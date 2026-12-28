package org.smalltech.hashtaglocal_backend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.AccountDeletionRequestEntity;
import org.smalltech.hashtaglocal_backend.entity.UserAuthProviderEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.AccountDeletionRequestStatus;
import org.smalltech.hashtaglocal_backend.repository.AccountDeletionRequestRepository;
import org.smalltech.hashtaglocal_backend.repository.UserAuthProviderRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.NewsletterExportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/** Whoever asked for their account's deletion gets no newsletter. Real Postgres, rolled back. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
// The suite shares one create-drop database: a fresh context makes sure the schema exists.
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class NewsletterExportIntegrationTest {

  @Autowired private NewsletterExportService service;
  @Autowired private UserRepository users;
  @Autowired private UserAuthProviderRepository providers;
  @Autowired private AccountDeletionRequestRepository deletions;

  private final String run = "nl" + System.nanoTime();

  @Test
  void onlyUsersWhoStayAreExported() {
    user("stays", null);
    user("changed-their-mind", AccountDeletionRequestStatus.CANCELLED);
    user("leaves", AccountDeletionRequestStatus.PENDING);
    user("left", AccountDeletionRequestStatus.COMPLETED);

    List<String> exported = service.emails().stream().filter(e -> e.startsWith(run)).toList();

    assertEquals(List.of(email("stays"), email("changed-their-mind")), exported);
  }

  private String email(String name) {
    return run + "-" + name + "@example.com";
  }

  private void user(String name, AccountDeletionRequestStatus deletion) {
    UserEntity user =
        users.save(UserEntity.builder().username(run + "-" + name).locale("en").build());
    providers.save(
        UserAuthProviderEntity.builder()
            .user(user)
            .providerType("GOOGLE")
            .providerUserId(run + "-" + name)
            .email(email(name))
            .build());
    if (deletion != null) {
      LocalDateTime now = LocalDateTime.now();
      deletions.save(
          AccountDeletionRequestEntity.builder()
              .user(user)
              .status(deletion)
              .requestedAt(now)
              .scheduledDeletionAt(now.plusHours(24))
              .build());
    }
  }
}
