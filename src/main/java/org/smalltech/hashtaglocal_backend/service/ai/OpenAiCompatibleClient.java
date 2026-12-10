package org.smalltech.hashtaglocal_backend.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Calls an OpenAI Chat Completions endpoint. This is how router0 is called ({@link AiClient},
 * {@link Router0Properties}).
 *
 * <ul>
 *   <li>A base URL ({@code https://host/v1}) gets {@code /chat/completions} appended; a full URL is
 *       used as is.
 *   <li>Sends {@code max_tokens}. If the server asks for {@code max_completion_tokens} instead,
 *       retries once with that. Likewise, a {@code temperature} the model does not accept is
 *       dropped and the call retried once.
 *   <li>Strips {@code <think>...</think>} blocks that reasoning models put before the answer, so
 *       the quiz parser sees only the answer.
 * </ul>
 *
 * <p>Never throws: every failure comes back as an {@link AiResult}.
 */
@Component
@Slf4j
public class OpenAiCompatibleClient {

  static final String CHAT_PATH = "/chat/completions";
  static final String MODELS_PATH = "/models";

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  // Long enough for a reply that uses all of a 4000-token limit, thinking included.
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(120);
  // A thinking block, also one cut off before its closing tag (the model ran out of tokens).
  private static final Pattern THINK_BLOCK = Pattern.compile("(?s)<think>.*?(</think>|$)");
  private static final int MAX_DETAIL_CHARS = 200;
  // Error bodies carry a readable "message" inside their JSON.
  private static final Pattern ERROR_MESSAGE =
      Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
  // ...and often a machine-readable "code", e.g. router0's model_not_found / model_not_allowed.
  private static final Pattern ERROR_CODE =
      Pattern.compile("\"code\"\\s*:\\s*\"([A-Za-z0-9_.\\-]{1,64})\"");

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
   * system} message. If the server rejects {@code max_tokens} or a non-default {@code temperature},
   * the call is retried without it.
   */
  public AiResult call(String endpoint, String model, String apiKey, AiRequest request) {
    if (endpoint == null || endpoint.isBlank()) {
      return AiResult.failure(AiFailure.BAD_REQUEST, "no endpoint configured");
    }
    String url = chatUrl(endpoint);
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
            && containsIgnoreCase(errorBody, "max_completion_tokens")) {
          tokenField = "max_completion_tokens";
        } else if (badRequest
            && temperature != null
            && containsIgnoreCase(errorBody, "temperature")) {
          temperature = null;
        } else {
          return classify(e.getStatusCode().value(), e.getResponseHeaders(), errorBody);
        }
      } catch (RestClientException e) {
        return transientFailure(e);
      }
    }
    try {
      String text = extractText(raw);
      String stop = finishReason(raw);
      if (text == null || text.isBlank()) {
        return AiResult.failure(
            AiFailure.INVALID_RESPONSE, "reply had no text (finish_reason=" + stop + ")");
      }
      if ("length".equals(stop)) {
        // The model hit max_tokens, so the answer is cut off and will likely not parse.
        log.warn("AI reply from {} was cut off at {} tokens", model, request.maxTokens());
      }
      return AiResult.success(text.trim());
    } catch (Exception e) {
      return AiResult.failure(
          AiFailure.INVALID_RESPONSE,
          "unreadable reply: " + shorten(SecretRedactor.redact(e.getMessage())));
    }
  }

  /**
   * The model ids listed at {@code endpoint}'s {@code /models} (OpenAI format: {@code
   * {"data":[{"id":...}]}}), or empty when they cannot be read. Never throws.
   */
  public List<String> listModels(String endpoint, String apiKey) {
    if (endpoint == null || endpoint.isBlank()) {
      return List.of();
    }
    try {
      JsonNode data = objectMapper.readTree(get(modelsUrl(endpoint), apiKey)).path("data");
      List<String> ids = new ArrayList<>();
      for (JsonNode model : data) {
        String id = model.path("id").asText("");
        if (!id.isBlank()) {
          ids.add(id);
        }
      }
      return ids.stream().distinct().sorted().toList();
    } catch (Exception e) {
      return List.of();
    }
  }

  /** GETs {@code url}; the key goes in a header, never in the URL. */
  protected String get(String url, String apiKey) {
    return restClient
        .get()
        .uri(url)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
        .retrieve()
        .body(String.class);
  }

  /** {@code https://host/v1} (or its chat URL) → {@code https://host/v1/models}. */
  static String modelsUrl(String url) {
    String chat = chatUrl(url);
    return chat.substring(0, chat.length() - CHAT_PATH.length()) + MODELS_PATH;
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

  /**
   * Chat messages: the system prompt (if any) as a {@code system} message, then the prompt. With
   * images, the user message's content is a list of parts: the text, then one {@code image_url}
   * part per image.
   */
  static List<Map<String, Object>> messages(AiRequest request) {
    Map<String, Object> user = Map.of("role", "user", "content", userContent(request));
    return request.hasSystem()
        ? List.of(Map.of("role", "system", "content", request.system()), user)
        : List.of(user);
  }

  private static Object userContent(AiRequest request) {
    if (!request.hasImages()) {
      return request.prompt();
    }
    List<Map<String, Object>> parts = new ArrayList<>();
    parts.add(Map.of("type", "text", "text", request.prompt()));
    for (String url : request.imageUrls()) {
      parts.add(Map.of("type", "image_url", "image_url", Map.of("url", url)));
    }
    return parts;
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
    return THINK_BLOCK.matcher(content).replaceAll("");
  }

  /** Why the model stopped, e.g. "stop" or "length" (hit max_tokens); "unknown" when not given. */
  String finishReason(String raw) throws Exception {
    return objectMapper
        .readTree(raw)
        .path("choices")
        .path(0)
        .path("finish_reason")
        .asText("unknown");
  }

  AiResult classify(int status, HttpHeaders headers, String body) {
    String detail = detail(status, body);
    if (status == 402
        || containsIgnoreCase(body, "insufficient_quota")
        || containsIgnoreCase(body, "insufficient credits")
        || containsIgnoreCase(body, "credit balance")) {
      return AiResult.keyFailure(AiFailure.QUOTA_EXHAUSTED, detail);
    }
    return switch (status) {
      case 429 -> AiResult.failure(AiFailure.RATE_LIMITED, retryAfter(headers), detail);
      // router0 answers 403 model_not_allowed for a model this key may not use: the key is fine.
      case 403 ->
          containsIgnoreCase(body, "model_not_allowed")
              ? AiResult.failure(AiFailure.MODEL_UNAVAILABLE, detail)
              : AiResult.keyFailure(AiFailure.AUTH_FAILED, detail);
      case 401 -> AiResult.keyFailure(AiFailure.AUTH_FAILED, detail);
      // Unknown model, or a wrong endpoint path; the detail shows which.
      case 404 -> AiResult.failure(AiFailure.MODEL_UNAVAILABLE, detail);
      case 400, 413, 422 ->
          containsIgnoreCase(body, "model_not_found")
                  || containsIgnoreCase(body, "model not found")
                  || containsIgnoreCase(body, "does not exist")
              ? AiResult.failure(AiFailure.MODEL_UNAVAILABLE, detail)
              : AiResult.failure(AiFailure.BAD_REQUEST, detail);
      default -> AiResult.failure(AiFailure.TRANSIENT, detail);
    };
  }

  private static AiResult transientFailure(RestClientException e) {
    // Timeouts and connection errors.
    return AiResult.failure(AiFailure.TRANSIENT, shorten(SecretRedactor.redact(e.getMessage())));
  }

  /** The Retry-After header in seconds (rounded up), or null when absent or unreadable. */
  static Duration retryAfter(HttpHeaders headers) {
    String value = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
    if (value == null) {
      return null;
    }
    try {
      return Duration.ofSeconds((long) Math.ceil(Double.parseDouble(value.trim())));
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /**
   * HTTP status plus the server's error message (or the start of the body), for logs and for the
   * Ops Dashboard. Anything key-shaped is masked, in case the server echoes part of the key back.
   */
  static String detail(int status, String body) {
    String text = body == null ? "" : body;
    Matcher message = ERROR_MESSAGE.matcher(text);
    Matcher code = ERROR_CODE.matcher(text);
    String prefix = code.find() ? status + " " + code.group(1) + ": " : status + " ";
    return prefix + shorten(SecretRedactor.redact(message.find() ? message.group(1) : body));
  }

  static String shorten(String text) {
    if (text == null) {
      return "";
    }
    String oneLine = text.replaceAll("\\s+", " ").trim();
    return oneLine.length() <= MAX_DETAIL_CHARS
        ? oneLine
        : oneLine.substring(0, MAX_DETAIL_CHARS) + "...";
  }

  static boolean containsIgnoreCase(String body, String fragment) {
    return body != null
        && body.toLowerCase(Locale.ROOT).contains(fragment.toLowerCase(Locale.ROOT));
  }
}
