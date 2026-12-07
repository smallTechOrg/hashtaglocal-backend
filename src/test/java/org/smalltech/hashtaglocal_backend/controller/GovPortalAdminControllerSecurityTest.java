package org.smalltech.hashtaglocal_backend.controller;

import static org.hamcrest.Matchers.containsString;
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
import org.smalltech.hashtaglocal_backend.dto.PortalReportDraftDTO;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.PortalEnum;
import org.smalltech.hashtaglocal_backend.model.UserRole;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.bbmp.BbmpReportDraftService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The gov portal draft calls the AI, so only admins may ask for one. */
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
            PortalReportDraftDTO.builder()
                .portal(PortalEnum.SMARTONEBLR)
                .draft(
                    BbmpReportDraftDTO.builder()
                        .category("Road Maintenance(Engg)")
                        .subCategory("Potholes")
                        .description("Huge pothole")
                        .build())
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
        .andExpect(jsonPath("$.data.portal").value("SMARTONEBLR"))
        .andExpect(jsonPath("$.data.draft.category").value("Road Maintenance(Engg)"))
        .andExpect(jsonPath("$.data.draft.sub_category").value("Potholes"))
        .andExpect(jsonPath("$.data.draft.description").value("Huge pothole"))
        .andExpect(jsonPath("$.error").doesNotExist());
  }

  @Test
  void aFailedDraftIsAnErrorWithoutData() throws Exception {
    when(service.draft(7L)).thenThrow(AiProviderException.notConfigured());

    mvc.perform(get(DRAFT).header("Authorization", "Bearer admin-token"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.error.message").value(containsString("router0")))
        .andExpect(jsonPath("$.error.errors[0].type").value("AI_UNAVAILABLE"))
        .andExpect(jsonPath("$.data").doesNotExist());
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
