package org.smalltech.hashtaglocal_backend.service.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Calls the AI connection saved in the Ops Dashboard. Every connection uses the OpenAI Chat
 * Completions format, which Claude, ChatGPT, Gemini, OpenRouter, DeepSeek, Groq and most others
 * also accept, e.g. {@code https://api.anthropic.com/v1}, {@code https://api.openai.com/v1}, {@code
 * https://generativelanguage.googleapis.com/v1beta/openai}.
 *
 * <ul>
 *   <li>A base URL ({@code https://host/v1}) gets {@code /chat/completions} appended; a full URL is
 *       used as is.
 *   <li>Sends {@code max_tokens}. If the server asks for {@code max_completion_tokens} instead (as
 *       OpenAI's reasoning models do), retries once with that. Likewise, a {@code temperature} the
 *       model does not accept is dropped and the call retried once.
 *   <li>Strips {@code <think>...</think>} blocks that reasoning models put before the answer, so
 *       the quiz parser sees only the answer.
 *   <li>A reasoning model counts its hidden reasoning against the token limit, so a small limit can
 *       be used up before any answer. A reply that comes back empty at the limit ({@code
 *       finish_reason: "length"}) is retried once with {@link
 *       RestAiProvider#REASONING_RETRY_MAX_TOKENS}.
 * </ul>
 *
 * <p>Never throws: every failure comes back as an {@link AiResult}.
 */
@Component
public class OpenAiCompatibleClient {

  static final String CHAT_PATH = "/chat/completions";

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

  private final RestClient restClient;
  private final ObjectMapper objectMapper;

  public OpenAiCompatibleClient(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
    requestFactory.setReadTimeout(READ_TIMEOUT);
    this.restClient = restClientBuilder.clone().requestFactory(requestFactory).build();
    this.objectMapper = objectMapper;
  }

  /** Sends one user prompt to {@code model} at {@code endpoint} using {@code apiKey}. */
  public AiResult call(String endpoint, String model, String apiKey, String prompt, int maxTokens) {
    return call(endpoint, model, apiKey, AiRequest.of(prompt, maxTokens));
  }

  /**
   * Sends {@code request} to {@code model} at {@code endpoint}. The system prompt goes as a {@code
   * system} message. If the server rejects {@code max_tokens} or a non-default {@code temperature}
   * (as OpenAI's reasoning models do), the call is retried without it.
   */
  public AiResult call(String endpoint, String model, String apiKey, AiRequest request) {
    if (endpoint == null || endpoint.isBlank()) {
      return AiResult.failure(AiFailure.BAD_REQUEST, "no endpoint configured");
    }
    String url = chatUrl(endpoint);
    Attempt first = callOnce(url, model, apiKey, request);
    if (first.emptyAtTokenLimit()
        && request.maxTokens() < RestAiProvider.REASONING_RETRY_MAX_TOKENS) {
      // Most likely a reasoning model that spent the whole budget thinking: give it room once.
      return callOnce(
              url, model, apiKey, request.withMaxTokens(RestAiProvider.REASONING_RETRY_MAX_TOKENS))
          .result();
    }
    return first.result();
  }

  /** One call's result, and whether it was empty because the token limit was reached. */
  private record Attempt(AiResult result, boolean emptyAtTokenLimit) {}

  private Attempt callOnce(String url, String model, String apiKey, AiRequest request) {
    String tokenField = "max_tokens";
    Double temperature = request.temperature();
    String raw;
    // At most one retry for each parameter the server may reject.
    for (int attempt = 0; ; attempt++) {
      try {
        raw = send(url, apiKey, body(model, request, tokenField, temperature));
        break;
      } catch (RestClientResponseException e) {
        String errorBody = e.getResponseBodyAsString();
        boolean badRequest = e.getStatusCode().value() == 400 && attempt < 2;
        if (badRequest
            && "max_tokens".equals(tokenField)
            && RestAiProvider.containsIgnoreCase(errorBody, "max_completion_tokens")) {
          tokenField = "max_completion_tokens";
        } else if (badRequest
            && temperature != null
            && RestAiProvider.containsIgnoreCase(errorBody, "temperature")) {
          temperature = null;
        } else {
          return new Attempt(
              classify(e.getStatusCode().value(), e.getResponseHeaders(), errorBody), false);
        }
      } catch (RestClientException e) {
        return new Attempt(transientFailure(e), false);
      }
    }
    try {
      String text = extractText(raw);
      if (text == null || text.isBlank()) {
        boolean atLimit = hitTokenLimit(raw);
        return new Attempt(
            AiResult.failure(
                AiFailure.INVALID_RESPONSE,
                atLimit ? "reply had no text (token limit reached)" : "reply had no text"),
            atLimit);
      }
      return new Attempt(AiResult.success(text.trim()), false);
    } catch (Exception e) {
      return new Attempt(
          AiResult.failure(
              AiFailure.INVALID_RESPONSE,
              "unreadable reply: " + RestAiProvider.shorten(SecretRedactor.redact(e.getMessage()))),
          false);
    }
  }

  /** Whether the reply stopped at the token limit ({@code finish_reason: "length"}). */
  boolean hitTokenLimit(String raw) throws Exception {
    return "length"
        .equals(objectMapper.readTree(raw).path("choices").path(0).path("finish_reason").asText());
  }

  /** Sends the request; the key goes in a header, never in the URL. */
  protected String send(String url, String apiKey, Map<String, Object> body) {
    return restClient
        .post()
        .uri(url)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .body(String.class);
  }

  /**
   * The request body, with the token limit under {@code tokenField} and {@code temperature} only
   * when not null.
   */
  static Map<String, Object> body(
      String model, AiRequest request, String tokenField, Double temperature) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", model);
    body.put("messages", messages(request));
    body.put(tokenField, request.maxTokens());
    if (temperature != null) {
      body.put("temperature", temperature);
    }
    return body;
  }

  /** Chat messages: the system prompt (if any) as a {@code system} message, then the prompt. */
  static List<Map<String, String>> messages(AiRequest request) {
    Map<String, String> user = Map.of("role", "user", "content", request.prompt());
    return request.hasSystem()
        ? List.of(Map.of("role", "system", "content", request.system()), user)
        : List.of(user);
  }

  /** {@code https://host/v1} → {@code https://host/v1/chat/completions}; a full URL is kept. */
  static String chatUrl(String url) {
    String trimmed = url.trim();
    while (trimmed.endsWith("/")) {
      trimmed = trimmed.substring(0, trimmed.length() - 1);
    }
    return trimmed.endsWith(CHAT_PATH) ? trimmed : trimmed + CHAT_PATH;
  }

  String extractText(String raw) throws Exception {
    String content =
        objectMapper
            .readTree(raw)
            .path("choices")
            .path(0)
            .path("message")
            .path("content")
            .asText("");
    return RestAiProvider.stripThinking(content);
  }

  AiResult classify(int status, HttpHeaders headers, String body) {
    String detail = RestAiProvider.detail(status, body);
    if (status == 402
        || RestAiProvider.containsIgnoreCase(body, "insufficient_quota")
        || RestAiProvider.containsIgnoreCase(body, "insufficient credits")
        || RestAiProvider.containsIgnoreCase(body, "credit balance")) {
      return AiResult.keyFailure(AiFailure.QUOTA_EXHAUSTED, detail);
    }
    return switch (status) {
      case 429 ->
          AiResult.failure(AiFailure.RATE_LIMITED, RestAiProvider.retryAfter(headers), detail);
      case 401, 403 -> AiResult.keyFailure(AiFailure.AUTH_FAILED, detail);
      // Unknown model, or a wrong endpoint path; the detail shows which.
      case 404 -> AiResult.failure(AiFailure.MODEL_UNAVAILABLE, detail);
      case 400, 413, 422 ->
          RestAiProvider.containsIgnoreCase(body, "model_not_found")
                  || RestAiProvider.containsIgnoreCase(body, "model not found")
                  || RestAiProvider.containsIgnoreCase(body, "does not exist")
              ? AiResult.failure(AiFailure.MODEL_UNAVAILABLE, detail)
              : AiResult.failure(AiFailure.BAD_REQUEST, detail);
      default -> AiResult.failure(AiFailure.TRANSIENT, detail);
    };
  }

  private static AiResult transientFailure(RestClientException e) {
    // Timeouts and connection errors.
    return AiResult.failure(
        AiFailure.TRANSIENT, RestAiProvider.shorten(SecretRedactor.redact(e.getMessage())));
  }
}
