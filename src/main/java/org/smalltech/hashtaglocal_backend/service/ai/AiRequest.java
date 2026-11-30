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
 */
public record AiRequest(String system, String prompt, int maxTokens, Double temperature) {

  /** A plain user prompt with no system prompt and the provider's default temperature. */
  public static AiRequest of(String prompt, int maxTokens) {
    return new AiRequest(null, prompt, maxTokens, null);
  }

  public boolean hasSystem() {
    return system != null && !system.isBlank();
  }
}
