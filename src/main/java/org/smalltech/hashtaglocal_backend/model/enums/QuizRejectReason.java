package org.smalltech.hashtaglocal_backend.model.enums;

/**
 * Why a generated quiz was rejected, by an admin or by the evaluator. Stored on {@code
 * quizzes.rejection_reason}; an empty {@code reviewed_by} means the evaluator rejected it.
 */
public enum QuizRejectReason {
  /** A fact, the marked answer or the explanation is wrong. */
  INACCURATE,
  /** The question is not about this locality. */
  NOT_LOCAL,
  /**
   * Unclear question, weak options, too easy or too hard, not interesting or relevant, or the
   * answer can be guessed from the question.
   */
  LOW_QUALITY,
  /** Repeats or closely paraphrases an earlier question. */
  DUPLICATE,
  /** Anything else; a note is required. */
  OTHER
}
