package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** A new generator prompt, which joins the rotation straight away. */
@Data
public class CreateQuizPromptRequest {

  @NotBlank
  @Size(max = 40)
  private String name;

  @NotBlank private String promptText;

  /** Only used by prompts with {topicBank}. */
  private List<@NotBlank @Size(max = 40) String> topics;
}
