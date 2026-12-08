package org.smalltech.hashtaglocal_backend.model.response;

import lombok.Builder;
import lombok.Data;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;

/** One version of a quiz prompt for the ops portal, with its results. */
@Data
@Builder
public class QuizPromptData {

  private Long id;

  /** Same for every version of the prompt. */
  private String key;

  private int version;
  private String name;
  private QuizPromptType type;
  private String promptText;

  /** The topics a prompt with {topicBank} picks from; empty when it does not use them. */
  private String topics;

  /** Generators: in the rotation. Evaluator: the version in use. */
  private boolean active;

  /** Taken out of the rotation automatically because its replies could not be read. */
  private boolean autoRemoved;

  private Long createdBy;

  /** Results of this version; null for prompts that do not write quizzes. */
  private QuizPromptStatsData stats;
}
