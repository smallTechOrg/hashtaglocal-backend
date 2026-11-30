package org.smalltech.hashtaglocal_backend.service.ai;

/**
 * One request to the AI.
 *
 * @param system instructions sent as the system prompt, kept apart from {@code prompt} so text in
 *     the prompt (e.g. a user's post) cannot pose as instructions; null for none
 * @param prompt the user message
 * @param maxTokens the reply length limit
 * @param temperature sampling temperature; null for the provider's own default. Use 0 where the
 *     same input must give the same answer (e.g. moderation).
 * @param priority how this request ranks for a turn in the shared request queue
 */
public record AiRequest(
    String system, String prompt, int maxTokens, Double temperature, Priority priority) {

  /**
   * Rank in the shared request queue ({@code ai.requests-per-minute}). Quizzes and the bulletin are
   * {@link #NORMAL}; feed moderation is {@link #LOW}, so a burst of posts cannot crowd them out.
   */
  public enum Priority {
    NORMAL,
    LOW
  }

  public AiRequest {
    priority = priority == null ? Priority.NORMAL : priority;
  }

  /** A {@link Priority#NORMAL} request. */
  public AiRequest(String system, String prompt, int maxTokens, Double temperature) {
    this(system, prompt, maxTokens, temperature, Priority.NORMAL);
  }

  /** A plain user prompt with no system prompt and the provider's default temperature. */
  public static AiRequest of(String prompt, int maxTokens) {
    return new AiRequest(null, prompt, maxTokens, null);
  }

  /** This request with a different token limit. */
  public AiRequest withMaxTokens(int newMaxTokens) {
    return new AiRequest(system, prompt, newMaxTokens, temperature, priority);
  }

  public boolean hasSystem() {
    return system != null && !system.isBlank();
  }
}
