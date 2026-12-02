package org.smalltech.hashtaglocal_backend.service.ai;

import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.springframework.http.HttpStatus;

/**
 * The AI (router0) could not be used: bad key, unknown model, rate limit, outage. Returned to the
 * caller as 502 AI_PROVIDER_ERROR, or 503 AI_UNAVAILABLE when no router0 key is configured at all
 * ({@link #notConfigured()}). The message is already sanitized: it never holds a key.
 */
public class AiProviderException extends DownstreamServiceException {

  /** Why the call failed; null when unknown. */
  private final AiFailure failure;

  public AiProviderException(String message) {
    this(message, null);
  }

  public AiProviderException(String message, AiFailure failure) {
    super(HttpStatus.BAD_GATEWAY, "AI_PROVIDER_ERROR", message);
    this.failure = failure;
  }

  private AiProviderException(HttpStatus status, String type, String message, AiFailure failure) {
    super(status, type, message);
    this.failure = failure;
  }

  /** AI is off because no router0 API key is configured: 503 AI_UNAVAILABLE. */
  public static AiProviderException notConfigured() {
    return new AiProviderException(
        HttpStatus.SERVICE_UNAVAILABLE,
        "AI_UNAVAILABLE",
        "AI is not available: no router0 API key is configured on the server.",
        AiFailure.NOT_CONFIGURED);
  }

  public AiFailure getFailure() {
    return failure;
  }

  /**
   * True for a short-lived failure (rate limit, outage, timeout) that may pass on its own. False
   * for a config problem (no key, bad key, unknown model, used-up quota) that needs someone to fix
   * it, so callers should stop rather than keep calling.
   */
  public boolean isTemporary() {
    return failure == AiFailure.RATE_LIMITED || failure == AiFailure.TRANSIENT;
  }
}
