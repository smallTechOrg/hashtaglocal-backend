package org.smalltech.hashtaglocal_backend.service.ai;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * {@code ai.router0}: router0, smallTech's OpenAI-compatible LLM gateway. Every AI call goes there;
 * there is no other provider. With no API key, AI is off and every AI feature reports itself
 * unavailable (see {@link AiClient}).
 */
@Configuration
@ConfigurationProperties(prefix = "ai.router0")
@Data
public class Router0Properties {

  /** OpenAI-compatible base URL; {@code /chat/completions} is appended. */
  private String baseUrl = "https://api.router0.smalltech.in/v1";

  /**
   * router0 API key ({@code ROUTER0_API_KEY}). On Cloud Run it is mounted from Secret Manager
   * ({@code hashtaglocal-router0-api-key}, staging {@code hashtaglocal-staging-router0-api-key}),
   * never a plain env var. Empty means AI is off.
   */
  @ToString.Exclude private String apiKey = "";

  /** Model id at router0, e.g. {@code claude-sonnet-5-5} or {@code claude-haiku-5-5}. */
  private String model = "claude-sonnet-5-5";

  public boolean hasApiKey() {
    return apiKey != null && !apiKey.isBlank();
  }
}
