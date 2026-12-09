package org.smalltech.hashtaglocal_backend.model.response;

import java.util.List;
import lombok.Builder;
import lombok.Data;

/** Everything the Prompts tab shows. */
@Data
@Builder
public class QuizPromptsOverviewData {

  /** Newest version of every generator prompt, best first. */
  private List<QuizPromptData> prompts;

  /** The generator with the best overall rate; null until one has an admin decision. */
  private String bestPromptKey;

  /** The evaluation prompt in use; null until the migration has added it. */
  private QuizPromptData evaluator;
}
