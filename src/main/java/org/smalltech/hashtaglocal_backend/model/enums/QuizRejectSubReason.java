package org.smalltech.hashtaglocal_backend.model.enums;

/**
 * The detail behind a rejection reason, set by the admin. Stored on {@code
 * quizzes.rejection_sub_reason}; each one belongs to exactly one {@link QuizRejectReason}.
 */
public enum QuizRejectSubReason {
  INACCURATE_ANSWER(QuizRejectReason.INACCURATE),
  INACCURATE_QUESTION(QuizRejectReason.INACCURATE),
  INACCURATE_DESCRIPTION(QuizRejectReason.INACCURATE),
  INACCURATE_LOCALITY(QuizRejectReason.INACCURATE),
  DUPLICATE_QUIZ(QuizRejectReason.DUPLICATE),
  LOW_QUALITY_GENERIC_FACT(QuizRejectReason.LOW_QUALITY),
  LOW_QUALITY_ANSWER_IN_QUESTION(QuizRejectReason.LOW_QUALITY),
  LOW_QUALITY_VERY_HARD(QuizRejectReason.LOW_QUALITY),
  LOW_QUALITY_INCONSISTENT_OPTIONS(QuizRejectReason.LOW_QUALITY);

  private final QuizRejectReason reason;

  QuizRejectSubReason(QuizRejectReason reason) {
    this.reason = reason;
  }

  /** The rejection reason this one explains. */
  public QuizRejectReason reason() {
    return reason;
  }
}
