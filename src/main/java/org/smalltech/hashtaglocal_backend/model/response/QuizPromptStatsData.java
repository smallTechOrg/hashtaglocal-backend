package org.smalltech.hashtaglocal_backend.model.response;

import lombok.Builder;
import lombok.Data;

/**
 * How the quizzes of one prompt version did. Rates are fractions (0.76 = 76%) and null when there
 * is nothing to divide by yet.
 */
@Data
@Builder
public class QuizPromptStatsData {

  /** Every quiz the prompt wrote, whatever happened to it. */
  private long generated;

  private long llmApproved;
  private long llmRejected;
  private long adminApproved;
  private long adminRejected;

  /** Passed the evaluator and are waiting for an admin. */
  private long pending;

  /** Replies that could not be read as a quiz; not in generated. They lower the LLM rate. */
  private long unreadable;

  private Double llmApproveRate;
  private Double adminApproveRate;

  /** LLM approve rate times admin approve rate; null until an admin has decided on a quiz. */
  private Double overallRate;
}
