package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.exception.InvalidRefreshTokenException;
import org.smalltech.hashtaglocal_backend.exception.ValidationExceptionHandler;
import org.smalltech.hashtaglocal_backend.resolver.OAuthServiceResolver;
import org.smalltech.hashtaglocal_backend.security.AuthCodeExchangeGuard;
import org.smalltech.hashtaglocal_backend.service.AuthRefreshService;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * The app logs the user out on a 401 from /auth/refresh and keeps them signed in on a 5xx, so a
 * refresh token that can't be used must come back as 401, never 500.
 */
class AuthControllerRefreshTest {

  private final AuthRefreshService authRefreshService = mock(AuthRefreshService.class);
  private MockMvc mockMvc;

  @BeforeEach
  void setup() {
    AuthController controller =
        new AuthController(
            authRefreshService,
            mock(OAuthServiceResolver.class),
            mock(AuthCodeExchangeGuard.class));
    mockMvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new ValidationExceptionHandler())
            .build();
  }

  @Test
  void anUnusableRefreshTokenIsAnswered401WithTheReason() throws Exception {
    when(authRefreshService.refreshTokens(eq("dead-token"), any(), any(), any()))
        .thenThrow(new InvalidRefreshTokenException("Session is inactive"));

    mockMvc
        .perform(
            post("/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refresh_token\":\"dead-token\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.message").value("Session is inactive"))
        .andExpect(jsonPath("$.error.errors[0].type").value("AUTH"));
  }
}
