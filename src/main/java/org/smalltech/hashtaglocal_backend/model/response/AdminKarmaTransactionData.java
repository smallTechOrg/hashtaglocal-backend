package org.smalltech.hashtaglocal_backend.model.response;

import java.time.LocalDateTime;
import lombok.Builder;
import lombok.Data;

/** One row of the ops karma log: who earned (or is owed) how much, for what, and its status. */
@Data
@Builder
public class AdminKarmaTransactionData {

  private Long id;
  private Long userId;
  private String username;
  private int points;

  /** KarmaTransactionType name, e.g. REPORT or QUIZ_CORRECT. */
  private String type;

  /** KarmaTransactionStatus name: PENDING, EARNED or REVOKED. */
  private String status;

  /** The issue action this karma came from; null for daily login and quiz karma. */
  private Long referenceActionId;

  private LocalDateTime createdAt;
}
