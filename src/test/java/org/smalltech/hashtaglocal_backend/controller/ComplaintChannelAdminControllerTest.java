package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;
import org.smalltech.hashtaglocal_backend.model.response.ComplaintChannelData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.DuplicateChannelException;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.InvalidChannelException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** {@code /admin/complaint-channels}: admins only, snake_case bodies, readable 400s. */
@WebMvcTest(ComplaintChannelAdminController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class ComplaintChannelAdminControllerTest {

  private static final String ADMIN = "Bearer admin-token";
  private static final String USER = "Bearer user-token";

  @Autowired private MockMvc mvc;
  @MockitoBean private ComplaintChannelService service;
  @MockitoBean private UserAuthSessionRepository sessions;

  @BeforeEach
  void setUp() {
    session("admin-token", UserRole.ADMIN);
    session("user-token", UserRole.USER);
  }

  @Test
  void listsChannelsForAdmins() throws Exception {
    when(service.list())
        .thenReturn(
            List.of(
                new ComplaintChannelData(
                    1L,
                    496L,
                    "#pune",
                    "Pune",
                    "PMC",
                    ComplaintPlatform.WHATSAPP,
                    "919689900002",
                    List.of(),
                    true,
                    null,
                    null)));
    mvc.perform(get("/admin/complaint-channels").header("Authorization", ADMIN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].locality_hashtag").value("#pune"))
        .andExpect(jsonPath("$[0].issue_types").isEmpty());
  }

  @Test
  void refusesNonAdmins() throws Exception {
    mvc.perform(get("/admin/complaint-channels").header("Authorization", USER))
        .andExpect(status().isForbidden());
    verify(service, never()).list();
  }

  @Test
  void explainsAnInvalidChannel() throws Exception {
    when(service.create(any()))
        .thenThrow(
            new InvalidChannelException(
                "A WhatsApp number must be an Indian mobile number: 10 digits starting with 6, 7, 8 or 9, with or without +91"));
    mvc.perform(
            post("/admin/complaint-channels")
                .header("Authorization", ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"locality_hashtag": "#pune", "authority": "PMC",
                     "platform": "WHATSAPP", "address": "123"}
                    """))
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.message")
                .value(
                    "A WhatsApp number must be an Indian mobile number: 10 digits starting with 6, 7, 8 or 9, with or without +91"));
  }

  @Test
  void namesTheMissingFieldInTheSameMessageShape() throws Exception {
    mvc.perform(
            post("/admin/complaint-channels")
                .header("Authorization", ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"locality_hashtag": "#pune", "authority": "PMC", "platform": "WHATSAPP"}
                    """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value("address is required"));
    verify(service, never()).create(any());
  }

  @Test
  void explainsAnUnknownPlatform() throws Exception {
    mvc.perform(
            post("/admin/complaint-channels")
                .header("Authorization", ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"locality_hashtag": "#pune", "authority": "PMC",
                     "platform": "SMS", "address": "9689900002"}
                    """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value("platform must be WHATSAPP, TWITTER or EMAIL"));
  }

  @Test
  void aDuplicateIsAConflict() throws Exception {
    when(service.create(any()))
        .thenThrow(
            new DuplicateChannelException("Pune already has the WhatsApp number 919689900002"));
    mvc.perform(
            post("/admin/complaint-channels")
                .header("Authorization", ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"locality_hashtag": "#pune", "authority": "PMC",
                     "platform": "WHATSAPP", "address": "9689900002"}
                    """))
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.message").value("Pune already has the WhatsApp number 919689900002"));
  }

  private void session(String token, UserRole role) {
    UserEntity user = UserEntity.builder().id(role == UserRole.ADMIN ? 1L : 2L).role(role).build();
    when(sessions.findByAccessToken(token))
        .thenReturn(
            Optional.of(
                UserAuthSessionEntity.builder()
                    .user(user)
                    .accessToken(token)
                    .accessTokenExpiryTs(Instant.now().getEpochSecond() + 3600)
                    .build()));
  }
}
