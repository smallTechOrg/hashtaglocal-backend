package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.config.SecurityConfig;
import org.smalltech.hashtaglocal_backend.dto.BbmpReportDraftDTO;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.UserRole;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.bbmp.BbmpReportDraftService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The BBMP draft calls the AI, so only admins may ask for one; the response never carries the
 * stored portal login, only whether there is one.
 */
@WebMvcTest(GovPortalAdminController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class GovPortalAdminControllerSecurityTest {

  private static final String DRAFT = "/admin/portal/report_issue/draft?issue_id=7";

  @Autowired private MockMvc mvc;
  @MockitoBean private BbmpReportDraftService service;
  @MockitoBean private UserAuthSessionRepository sessions;

  @BeforeEach
  void setUp() {
    session("admin-token", 1L, UserRole.ADMIN);
    session("user-token", 2L, UserRole.USER);
    when(service.draft(7L))
        .thenReturn(
            BbmpReportDraftDTO.builder()
                .category("Road Maintenance(Engg)")
                .subCategory("Potholes")
                .description("Huge pothole")
                .descriptionSource(BbmpReportDraftDTO.FROM_ISSUE)
                .loginConfigured(true)
                .build());
  }

  @Test
  void anonymousCallersAreRejected() throws Exception {
    mvc.perform(get(DRAFT)).andExpect(status().isUnauthorized());
    verify(service, never()).draft(any());
  }

  @Test
  void nonAdminUsersAreForbidden() throws Exception {
    mvc.perform(get(DRAFT).header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    verify(service, never()).draft(any());
  }

  @Test
  void adminsGetTheDraftInSnakeCase() throws Exception {
    mvc.perform(get(DRAFT).header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.category").value("Road Maintenance(Engg)"))
        .andExpect(jsonPath("$.data.sub_category").value("Potholes"))
        .andExpect(jsonPath("$.data.description_source").value("ISSUE"))
        .andExpect(jsonPath("$.data.login_configured").value(true))
        .andExpect(jsonPath("$.data.username").doesNotExist())
        .andExpect(jsonPath("$.data.password").doesNotExist());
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
