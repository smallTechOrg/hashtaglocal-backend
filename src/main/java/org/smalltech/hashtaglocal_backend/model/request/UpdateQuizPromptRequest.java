package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Edit of a prompt. A changed {@code promptText} adds a new version (its results start from zero);
 * a changed name or topic list alone is saved on the current version. Missing fields stay as they
 * are.
 */
@Data
public class UpdateQuizPromptRequest {

  @Size(max = 40)
  private String name;

  private String promptText;

  /** Comma-separated. A new list is saved on the current version, without adding one. */
  @Size(max = 1000)
  private String topics;
}
