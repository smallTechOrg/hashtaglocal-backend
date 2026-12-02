package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.config.SecurityConfig;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.UserRole;
import org.smalltech.hashtaglocal_backend.model.response.AiConnectionTestData;
import org.smalltech.hashtaglocal_backend.model.response.AiProviderData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.AiProviderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The AI connection routes are admin-only, enforced on the backend by the real security chain and
 * auth filter (not just by hiding the page), and the connection can no longer be changed over the
 * API.
 */
@WebMvcTest(AiProviderAdminController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class AiProviderAdminControllerSecurityTest {

  @Autowired private MockMvc mvc;
  @MockitoBean private AiProviderService service;
  @MockitoBean private UserAuthSessionRepository sessions;

  private final AiProviderData data =
      AiProviderData.builder()
          .provider("router0")
          .endpoint("https://api.router0.smalltech.in/v1")
          .model("claude-sonnet-5-5")
          .configured(false)
          .build();

  @BeforeEach
  void setUp() {
    session("admin-token", 1L, UserRole.ADMIN);
    session("user-token", 2L, UserRole.USER);
    when(service.get()).thenReturn(data);
    when(service.test())
        .thenReturn(AiConnectionTestData.builder().success(false).message("AI is off").build());
  }

  @Test
  void anonymousCallersAreRejected() throws Exception {
    mvc.perform(get("/admin/ai-provider")).andExpect(status().isUnauthorized());
    mvc.perform(post("/admin/ai-provider/test")).andExpect(status().isUnauthorized());
    verify(service, never()).get();
    verify(service, never()).test();
  }

  @Test
  void nonAdminUsersAreForbidden() throws Exception {
    mvc.perform(get("/admin/ai-provider").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/admin/ai-provider/test").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    verify(service, never()).get();
    verify(service, never()).test();
  }

  @Test
  void adminsCanReadAndTestAndTheKeyIsNeverInTheResponse() throws Exception {
    mvc.perform(get("/admin/ai-provider").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.provider").value("router0"))
        .andExpect(jsonPath("$.data.configured").value(false))
        .andExpect(jsonPath("$.data.api_key").doesNotExist());
    mvc.perform(post("/admin/ai-provider/test").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.success").value(false));
  }

  @Test
  void theConnectionCannotBeChangedOverTheApi() throws Exception {
    mvc.perform(put("/admin/ai-provider").header("Authorization", "Bearer admin-token"))
        .andExpect(status().is4xxClientError());
    mvc.perform(delete("/admin/ai-provider").header("Authorization", "Bearer admin-token"))
        .andExpect(status().is4xxClientError());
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
