package org.smalltech.hashtaglocal_backend.controller;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.config.SecurityConfig;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.UserRole;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.NewsletterExportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The file holds every user's address, so only admins get it. */
@WebMvcTest(NewsletterAdminController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class NewsletterAdminControllerTest {

  private static final String FILE = "/admin/newsletter/emails.csv";

  @Autowired private MockMvc mvc;
  @MockitoBean private NewsletterExportService service;
  @MockitoBean private UserAuthSessionRepository sessions;

  @BeforeEach
  void setUp() {
    session("admin-token", 1L, UserRole.ADMIN);
    session("user-token", 2L, UserRole.USER);
  }

  @Test
  void onlyAdminsGetTheFile() throws Exception {
    mvc.perform(get(FILE)).andExpect(status().isUnauthorized());
    mvc.perform(get(FILE).header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    verify(service, never()).emails();
  }

  @Test
  void theFileHasOneAddressPerLineAndIsNotCached() throws Exception {
    when(service.emails()).thenReturn(List.of("asha@example.com", "ravi@example.com"));

    mvc.perform(get(FILE).header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("text/csv"))
        .andExpect(content().string("email\nasha@example.com\nravi@example.com\n"))
        .andExpect(
            header().string("Content-Disposition", "attachment; filename=\"local-newsletter.csv\""))
        .andExpect(header().string("Cache-Control", containsString("no-store")));
  }

  private void session(String token, Long userId, UserRole role) {
    UserEntity user = UserEntity.builder().id(userId).username("u" + userId).role(role).build();
    UserAuthSessionEntity session =
        UserAuthSessionEntity.builder()
            .user(user)
            .accessToken(token)
            .accessTokenExpiryTs(Instant.now().getEpochSecond() + 3600)
            .build();
    when(sessions.findByAccessToken(token)).thenReturn(Optional.of(session));
  }
}
