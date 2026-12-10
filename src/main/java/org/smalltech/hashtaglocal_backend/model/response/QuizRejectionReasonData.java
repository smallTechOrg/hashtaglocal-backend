package org.smalltech.hashtaglocal_backend.model.response;

import lombok.AllArgsConstructor;
import lombok.Data;

/** How many of a prompt version's quizzes were rejected for one reason, and by whom. */
@Data
@AllArgsConstructor
public class QuizRejectionReasonData {

  /** "LLM" when the evaluator rejected it, "ADMIN" when a reviewer did. */
  private String rejectedBy;

  private String reason;
  private long count;
}
