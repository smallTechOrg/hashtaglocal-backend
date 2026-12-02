package org.smalltech.hashtaglocal_backend.model.response;

import java.time.LocalDateTime;
import lombok.Builder;
import lombok.Value;

/** One change of the AI model, for the audit list in the Ops Dashboard. */
@Value
@Builder
public class AiModelChangeData {

  /** The model set; null when reverted to the server default ({@code ROUTER0_MODEL}). */
  String model;

  String previousModel;

  Long changedBy;

  /** The admin's username, when known. */
  String changedByName;

  LocalDateTime changedAt;
}
