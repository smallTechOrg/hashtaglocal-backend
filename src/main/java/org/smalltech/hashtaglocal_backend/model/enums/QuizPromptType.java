package org.smalltech.hashtaglocal_backend.model.enums;

/** What a row in {@code quiz_prompts} is used for. */
public enum QuizPromptType {
  /** Writes a quiz. Several are rotated, so their results can be compared. */
  GENERATOR,
  /** Checks a generated quiz for quality and accuracy. */
  EVALUATOR
}
