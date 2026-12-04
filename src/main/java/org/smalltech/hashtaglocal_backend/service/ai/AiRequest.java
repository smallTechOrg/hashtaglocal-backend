package org.smalltech.hashtaglocal_backend.service.ai;

import java.util.List;

/**
 * One request to the AI.
 *
 * @param system instructions sent as the system prompt, kept apart from {@code prompt} so text in
 *     the prompt (e.g. a user's post) cannot pose as instructions; null for none
 * @param prompt the user message
 * @param maxTokens the reply length limit
 * @param temperature sampling temperature; null for the provider's own default. Use 0 where the
 *     same input must give the same answer (e.g. moderation).
 * @param imageUrls images sent with the prompt ({@code http(s)} or {@code data:} URLs), in order;
 *     empty for a text-only request. router0 passes them to the model, which must accept images.
 */
public record AiRequest(
    String system, String prompt, int maxTokens, Double temperature, List<String> imageUrls) {

  public AiRequest {
    imageUrls = imageUrls == null ? List.of() : List.copyOf(imageUrls);
  }

  /** A text-only request. */
  public AiRequest(String system, String prompt, int maxTokens, Double temperature) {
    this(system, prompt, maxTokens, temperature, List.of());
  }

  /** A plain user prompt with no system prompt and the provider's default temperature. */
  public static AiRequest of(String prompt, int maxTokens) {
    return new AiRequest(null, prompt, maxTokens, null);
  }

  public boolean hasSystem() {
    return system != null && !system.isBlank();
  }

  public boolean hasImages() {
    return !imageUrls.isEmpty();
  }

  /** The same request without its images. */
  public AiRequest withoutImages() {
    return new AiRequest(system, prompt, maxTokens, temperature);
  }
}
