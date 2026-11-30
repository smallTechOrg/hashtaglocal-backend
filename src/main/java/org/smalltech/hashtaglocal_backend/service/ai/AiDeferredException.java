package org.smalltech.hashtaglocal_backend.service.ai;

/**
 * The AI was <em>not called</em> and the request should be tried again later: the shared request
 * queue is longer than {@link AiFallbackChain#MAX_QUEUE_WAIT}, or the wait for a turn was
 * interrupted (e.g. shutdown). Nothing is wrong with the provider or its config. It counts as a
 * temporary failure ({@link #isTemporary()}), so callers that already handle a rate limit handle
 * this too; feed moderation leaves the post pending for the sweeper instead of flagging it.
 */
public class AiDeferredException extends AiProviderException {

  public AiDeferredException(String message) {
    super(message, AiFailure.RATE_LIMITED);
  }
}
