package org.smalltech.hashtaglocal_backend.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.smalltech.hashtaglocal_backend.config.SecurityConfig;
import org.smalltech.hashtaglocal_backend.exception.InvalidRefreshTokenException;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.resolver.OAuthServiceResolver;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.security.AuthCodeExchangeGuard;
import org.smalltech.hashtaglocal_backend.service.AuthRefreshService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The app logs the user out on a 401 from /auth/refresh and keeps them signed in on a 5xx, so a
 * refresh token that can't be used must come back as 401, never 500. The real security chain is
 * loaded, so a change to it that rewrites this answer fails here.
 */
@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class AuthControllerRefreshTest {

  @Autowired private MockMvc mvc;
  @MockitoBean private AuthRefreshService authRefreshService;
  @MockitoBean private OAuthServiceResolver oAuthServiceResolver;
  @MockitoBean private AuthCodeExchangeGuard authCodeExchangeGuard;
  @MockitoBean private UserAuthSessionRepository sessions;

  @ParameterizedTest
  @ValueSource(
      strings = {"Invalid refresh token", "Session is inactive", "Refresh token has expired"})
  void anUnusableRefreshTokenIsAnswered401WithOneMessageWhateverTheReason(String reason)
      throws Exception {
    when(authRefreshService.refreshTokens(eq("dead-token"), any(), any(), any()))
        .thenThrow(new InvalidRefreshTokenException(reason));

    mvc.perform(
            post("/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refresh_token\":\"dead-token\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.message").value(InvalidRefreshTokenException.CLIENT_MESSAGE))
        .andExpect(jsonPath("$.error.errors[0].type").value("AUTH"))
        .andExpect(
            jsonPath("$.error.errors[0].message")
                .value(InvalidRefreshTokenException.CLIENT_MESSAGE))
        .andExpect(content().string(not(containsString(reason))));
  }
}
