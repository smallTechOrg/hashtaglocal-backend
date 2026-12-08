package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectSubReason;

/**
 * Admin rejection of one pending quiz: a reason, plus an optional sub-reason and a note (required
 * when the reason is OTHER).
 */
@Data
public class RejectQuizRequest {

  @NotNull private QuizRejectReason reason;

  /** Optional detail; must be one of the chosen reason's own. */
  private QuizRejectSubReason subReason;

  @Size(max = 300)
  private String note;
}
