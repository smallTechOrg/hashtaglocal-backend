package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The AI connection routes are admin-only, enforced on the backend by the real security chain and
 * auth filter (not just by hiding the page). Only the model can be changed, and the change is
 * recorded against the admin's user id.
 */
@WebMvcTest(AiProviderAdminController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class AiProviderAdminControllerSecurityTest {

  @Autowired private MockMvc mvc;
  @MockitoBean private AiProviderService service;
  @MockitoBean private UserAuthSessionRepository sessions;

  private static final MediaType JSON = MediaType.APPLICATION_JSON;
  private static final String MODEL = "{\"model\":\"gemini-4-argon\"}";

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
    when(service.test(any()))
        .thenReturn(AiConnectionTestData.builder().success(false).message("AI is off").build());
    when(service.setModel(any(), anyLong())).thenReturn(data);
    when(service.useServerDefault(anyLong())).thenReturn(data);
    when(service.availableModels()).thenReturn(java.util.List.of("gemini-4-argon"));
  }

  @Test
  void anonymousCallersAreRejected() throws Exception {
    mvc.perform(get("/admin/ai-provider")).andExpect(status().isUnauthorized());
    mvc.perform(post("/admin/ai-provider/test")).andExpect(status().isUnauthorized());
    mvc.perform(put("/admin/ai-provider/model").contentType(JSON).content(MODEL))
        .andExpect(status().isUnauthorized());
    mvc.perform(delete("/admin/ai-provider/model")).andExpect(status().isUnauthorized());
    mvc.perform(get("/admin/ai-provider/models")).andExpect(status().isUnauthorized());
    verify(service, never()).get();
    verify(service, never()).test(any());
    verify(service, never()).setModel(any(), any());
  }

  @Test
  void nonAdminUsersAreForbidden() throws Exception {
    mvc.perform(get("/admin/ai-provider").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/admin/ai-provider/test").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(
            put("/admin/ai-provider/model")
                .header("Authorization", "Bearer user-token")
                .contentType(JSON)
                .content(MODEL))
        .andExpect(status().isForbidden());
    mvc.perform(delete("/admin/ai-provider/model").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/admin/ai-provider/models").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    verify(service, never()).get();
    verify(service, never()).test(any());
    verify(service, never()).setModel(any(), any());
    verify(service, never()).useServerDefault(any());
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
  void adminsCanTestAGivenModel() throws Exception {
    mvc.perform(
            post("/admin/ai-provider/test")
                .header("Authorization", "Bearer admin-token")
                .contentType(JSON)
                .content(MODEL))
        .andExpect(status().isOk());
    verify(service).test("gemini-4-argon");
  }

  @Test
  void adminsCanChangeTheModelAndTheChangeIsRecordedAgainstThem() throws Exception {
    mvc.perform(
            put("/admin/ai-provider/model")
                .header("Authorization", "Bearer admin-token")
                .contentType(JSON)
                .content(MODEL))
        .andExpect(status().isOk());
    verify(service).setModel(eq("gemini-4-argon"), eq(1L));
    mvc.perform(delete("/admin/ai-provider/model").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk());
    verify(service).useServerDefault(1L);
    mvc.perform(get("/admin/ai-provider/models").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0]").value("gemini-4-argon"));
  }

  @Test
  void aBlankOrOddModelIsRejectedBeforeAnyCall() throws Exception {
    for (String body : new String[] {"{\"model\":\"\"}", "{\"model\":\"a b\"}", "{}"}) {
      mvc.perform(
              put("/admin/ai-provider/model")
                  .header("Authorization", "Bearer admin-token")
                  .contentType(JSON)
                  .content(body))
          .andExpect(status().isBadRequest());
    }
    verify(service, never()).setModel(any(), any());
  }

  @Test
  void theKeyAndEndpointCannotBeChangedOverTheApi() throws Exception {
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
