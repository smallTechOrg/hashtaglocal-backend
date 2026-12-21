package org.smalltech.hashtaglocal_backend.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.smalltech.hashtaglocal_backend.model.enums.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.response.BannerReachData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.AppBannerService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** {@code /admin/banners/reach}: platform is read in any case, like the app's /active endpoint. */
@WebMvcTest(AppBannerAdminController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class AppBannerAdminControllerTest {

  private static final String ADMIN = "Bearer admin-token";

  @Autowired private MockMvc mvc;
  @MockitoBean private AppBannerService service;
  @MockitoBean private UserAuthSessionRepository sessions;

  @BeforeEach
  void setUp() {
    UserEntity admin = UserEntity.builder().id(1L).username("u1").role(UserRole.ADMIN).build();
    when(sessions.findByAccessToken("admin-token"))
        .thenReturn(
            Optional.of(
                UserAuthSessionEntity.builder()
                    .user(admin)
                    .accessToken("admin-token")
                    .accessTokenExpiryTs(Instant.now().getEpochSecond() + 3600)
                    .build()));
    when(service.reach(any(), any(), any())).thenReturn(new BannerReachData(3, 10, "1.0.24"));
  }

  @Test
  void reachTakesPlatformInAnyCase() throws Exception {
    mvc.perform(
            get("/admin/banners/reach")
                .param("platform", "android")
                .param("max_version", "1.0.24")
                .header("Authorization", ADMIN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.users").value(3));
    verify(service).reach(null, "1.0.24", BannerPlatform.ANDROID);

    mvc.perform(get("/admin/banners/reach").param("platform", "Ios").header("Authorization", ADMIN))
        .andExpect(status().isOk());
    verify(service).reach(null, null, BannerPlatform.IOS);
  }

  @Test
  void reachWithoutPlatformCountsAllPlatforms() throws Exception {
    mvc.perform(get("/admin/banners/reach").header("Authorization", ADMIN))
        .andExpect(status().isOk());
    verify(service).reach(isNull(), isNull(), isNull());
  }

  private int create(String versions) throws Exception {
    return mvc.perform(
            post("/admin/banners")
                .header("Authorization", ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"INFO\",\"title\":\"t\",\"message\":\"m\"," + versions + "}"))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  @Test
  void aBannerVersionMustBeNumbersSeparatedByDots() throws Exception {
    assertEquals(400, create("\"min_version\":\"abc\""));
    assertEquals(400, create("\"max_version\":\"v1.0.5\""));
    assertEquals(400, create("\"max_version\":\"1.0.\""));
    assertEquals(400, create("\"min_version\":\"1.0.5-beta\""));
  }

  @Test
  void aValidOrEmptyBannerVersionIsAccepted() throws Exception {
    assertEquals(201, create("\"min_version\":\"1.0.10\",\"max_version\":\"1.0.24\""));
    assertEquals(201, create("\"max_version\":\"2\""));
    assertEquals(201, create("\"min_version\":\"\",\"max_version\":null"));
    assertEquals(201, create("\"platform\":\"ALL\""));
  }

  @Test
  void reachRejectsAnUnknownPlatformWithAMessage() throws Exception {
    mvc.perform(get("/admin/banners/reach").param("platform", "web").header("Authorization", ADMIN))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value("platform must be ALL, ANDROID or IOS"));
    verify(service, never()).reach(any(), any(), any());
  }
}
