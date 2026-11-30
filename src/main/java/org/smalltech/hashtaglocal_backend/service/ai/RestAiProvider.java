package org.smalltech.hashtaglocal_backend.service.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Shared plumbing for the REST providers: send the request, turn HTTP errors into {@link
 * AiFailure}s, and pull the text out of a good reply. Subclasses supply only the API specifics.
 */
abstract class RestAiProvider implements AiProvider {

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  // A hung call would stop the chain from ever falling back, so every call has a deadline.
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);
  private static final int MAX_DETAIL_CHARS = 200;
  // All three providers put a readable "message" inside their JSON error body.
  private static final Pattern ERROR_MESSAGE =
      Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
  // Reasoning models may put their thinking before the answer; callers want only the answer.
  private static final Pattern THINK_BLOCK = Pattern.compile("(?s)<think>.*?</think>");
  private static final Pattern UNCLOSED_THINK = Pattern.compile("(?s)<think>.*$");

  protected final RestClient restClient;
  protected final ObjectMapper objectMapper;

  protected RestAiProvider(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
    requestFactory.setReadTimeout(READ_TIMEOUT);
    this.restClient = restClientBuilder.clone().requestFactory(requestFactory).build();
    this.objectMapper = objectMapper;
  }

  @Override
  public final AiResult call(String model, String apiKey, String prompt, int maxTokens) {
    return call(model, apiKey, AiRequest.of(prompt, maxTokens));
  }

  /**
   * The token limit for the one retry when a reply came back empty because it hit the limit. A
   * reasoning (thinking) model counts its hidden reasoning against the limit, so a limit sized for
   * the answer alone (e.g. moderation's 300) can be used up before any answer is written.
   */
  static final int REASONING_RETRY_MAX_TOKENS = 4000;

  @Override
  public final AiResult call(String model, String apiKey, AiRequest request) {
    Attempt first = callOnce(model, apiKey, request);
    if (first.emptyAtTokenLimit() && request.maxTokens() < REASONING_RETRY_MAX_TOKENS) {
      // Most likely a reasoning model that spent the whole budget thinking: give it room once.
      return callOnce(model, apiKey, request.withMaxTokens(REASONING_RETRY_MAX_TOKENS)).result();
    }
    return first.result();
  }

  /** One call's result, and whether it was empty because the token limit was reached. */
  private record Attempt(AiResult result, boolean emptyAtTokenLimit) {}

  private Attempt callOnce(String model, String apiKey, AiRequest request) {
    String raw;
    try {
      raw = send(model, apiKey, request);
    } catch (RestClientResponseException e) {
      return new Attempt(
          classify(e.getStatusCode().value(), e.getResponseHeaders(), e.getResponseBodyAsString()),
          false);
    } catch (RestClientException e) {
      // Timeouts and connection errors.
      return new Attempt(
          AiResult.failure(AiFailure.TRANSIENT, shorten(SecretRedactor.redact(e.getMessage()))),
          false);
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
          AiResult.failure(AiFailure.INVALID_RESPONSE, "unreadable reply: " + e.getMessage()),
          false);
    }
  }

  /** Sends the request and returns the raw response body. HTTP errors are thrown by RestClient. */
  protected abstract String send(String model, String apiKey, AiRequest request);

  /** The reply text from a successful response body. */
  protected abstract String extractText(String raw) throws Exception;

  /** Whether a successful response body says the reply stopped at the token limit. */
  protected abstract boolean hitTokenLimit(String raw) throws Exception;

  /**
   * {@code text} without reasoning blocks: complete {@code <think>...</think>} blocks, and an
   * unclosed one cut off by the token limit (which would otherwise be mistaken for the answer).
   */
  static String stripThinking(String text) {
    String withoutBlocks = THINK_BLOCK.matcher(text).replaceAll("");
    return UNCLOSED_THINK.matcher(withoutBlocks).replaceAll("");
  }

  /** Maps an HTTP error to a failure type. */
  abstract AiResult classify(int status, HttpHeaders headers, String body);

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
   * HTTP status plus the provider's error message (or the start of the body), for logs and for the
   * Ops Dashboard. Some providers echo part of the key back (e.g. "Incorrect API key provided:
   * sk-ab***yz"), so anything key-shaped is masked.
   */
  static String detail(int status, String body) {
    Matcher message = ERROR_MESSAGE.matcher(body == null ? "" : body);
    return status + " " + shorten(SecretRedactor.redact(message.find() ? message.group(1) : body));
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
