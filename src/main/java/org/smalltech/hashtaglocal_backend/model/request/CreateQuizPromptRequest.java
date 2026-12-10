package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** A new generator prompt, which joins the rotation straight away. */
@Data
public class CreateQuizPromptRequest {

  @NotBlank
  @Size(max = 40)
  private String name;

  @NotBlank private String promptText;

  /** Comma-separated, e.g. "History, Food". Only used by prompts with {topicBank}. */
  @Size(max = 1000)
  private String topics;
}
