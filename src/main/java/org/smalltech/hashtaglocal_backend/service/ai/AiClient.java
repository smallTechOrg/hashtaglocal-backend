package org.smalltech.hashtaglocal_backend.service.ai;

import jakarta.annotation.PostConstruct;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Sends a prompt to the AI. Every AI feature goes through here: quiz generation and review, the
 * bulletin weather summary and quiz explanation ({@code BulletinAiClient}), and feed moderation
 * ({@code AiFeedModerationClient}).
 *
 * <p>Every call goes to <b>router0</b> ({@link Router0Properties}), through {@link
 * OpenAiCompatibleClient}. There is no other provider and no fallback. With no {@code
 * ROUTER0_API_KEY}, AI is off: {@link #complete} throws an {@link AiProviderException} with {@link
 * AiFailure#NOT_CONFIGURED} (HTTP 503 AI_UNAVAILABLE) without calling anything.
 */
@Component
@Slf4j
public class AiClient {

  /** The reply text and which provider/model wrote it, e.g. "router0/claude-sonnet-5-5". */
  public record AiCompletion(String text, String generatedBy) {}

  static final String PROVIDER = "router0";

  /** Fits {@code quizzes.generated_by} (100 chars). */
  private static final int MAX_LABEL = 100;

  private final Router0Properties properties;
  private final OpenAiCompatibleClient client;

  public AiClient(Router0Properties properties, OpenAiCompatibleClient client) {
    this.properties = properties;
    this.client = client;
  }

  @PostConstruct
  void logStatus() {
    if (isConfigured()) {
      log.info("AI: router0 at {}, model {}", properties.getBaseUrl(), properties.getModel());
    } else {
      log.warn("AI: off, ROUTER0_API_KEY is not set. AI features report themselves unavailable.");
    }
  }

  /** True when a router0 key is set, so AI calls are made at all. */
  public boolean isConfigured() {
    return properties.hasApiKey();
  }

  public String endpoint() {
    return properties.getBaseUrl();
  }

  public String model() {
    return properties.getModel();
  }

  /** "router0/model", recorded on each quiz as who wrote it. */
  public String label() {
    String label = PROVIDER + "/" + properties.getModel();
    return label.length() <= MAX_LABEL ? label : label.substring(0, MAX_LABEL);
  }

  /**
   * The reply, or empty when it had no usable text (the caller may retry).
   *
   * @throws AiProviderException when AI is off or the call fails
   */
  public Optional<AiCompletion> complete(String prompt, int maxTokens) {
    return complete(AiRequest.of(prompt, maxTokens));
  }

  /**
   * Like {@link #complete(String, int)}, with a system prompt and temperature.
   *
   * @throws AiProviderException when AI is off or the call fails
   */
  public Optional<AiCompletion> complete(AiRequest request) {
    if (!isConfigured()) {
      throw AiProviderException.notConfigured();
    }
    AiResult result = call(request);
    if (result.isSuccess()) {
      log.info("AI reply from {}", label());
      return Optional.of(new AiCompletion(result.text(), label()));
    }
    String detail = SecretRedactor.redact(result.detail(), properties.getApiKey());
    log.warn("AI {} failed: {} ({})", label(), result.failure(), detail);
    if (result.failure() == AiFailure.INVALID_RESPONSE) {
      return Optional.empty();
    }
    throw new AiProviderException(
        describe(result.failure()) + " [" + label() + "]: " + detail, result.failure());
  }

  /**
   * One call with no exception, for the Ops Dashboard's "Test". When AI is off, returns a
   * NOT_CONFIGURED failure without calling anything. The detail is already redacted.
   */
  public AiResult test(String prompt, int maxTokens) {
    if (!isConfigured()) {
      return AiResult.failure(AiFailure.NOT_CONFIGURED, "ROUTER0_API_KEY is not set");
    }
    AiResult result = call(AiRequest.of(prompt, maxTokens));
    return result.isSuccess()
        ? result
        : AiResult.failure(
            result.failure(), SecretRedactor.redact(result.detail(), properties.getApiKey()));
  }

  private AiResult call(AiRequest request) {
    return client.call(
        properties.getBaseUrl(), properties.getModel(), properties.getApiKey(), request);
  }

  /** A short, admin-facing description of a failure type. */
  public static String describe(AiFailure failure) {
    return switch (failure) {
      case NOT_CONFIGURED -> "AI is off: no router0 API key is configured";
      case RATE_LIMITED -> "router0 rate limit reached, try again shortly";
      case QUOTA_EXHAUSTED -> "router0 quota or credit used up";
      case AUTH_FAILED -> "router0 rejected the API key";
      case MODEL_UNAVAILABLE -> "AI model not found or not available at router0";
      case TRANSIENT -> "router0 unreachable or failing";
      case INVALID_RESPONSE -> "router0 reply had no usable text";
      case BAD_REQUEST -> "router0 rejected the request";
    };
  }
}
