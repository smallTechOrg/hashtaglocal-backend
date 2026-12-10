package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** Adds a generator prompt to the rotation or removes it. */
@Data
public class QuizPromptRotationRequest {

  @NotNull private Boolean active;
}
