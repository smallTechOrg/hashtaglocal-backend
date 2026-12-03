package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;

/**
 * A draft BBMP complaint for one issue, for the Ops Review page to show before the reviewer files
 * it. Null fields are unknown: the reviewer fills them in.
 */
@Value
@Builder
public class BbmpReportDraftDTO {

  public static final String FROM_ISSUE = "ISSUE";
  public static final String FROM_AI = "AI";

  /** The portal category, spelled as in the list; null when the AI could not pick one. */
  String category;

  /** One of the category's sub-categories; null when the AI could not pick one. */
  String subCategory;

  /** The description as the portal accepts it (letters and spaces only); null when none. */
  String description;

  /** {@code ISSUE} when the description is the reporter's, {@code AI} when the AI wrote it. */
  String descriptionSource;

  /** Who made the draft, e.g. {@code router0/claude-sonnet-5-5}; null when the AI was not used. */
  String generatedBy;

  /**
   * Why the draft is incomplete (AI off or failed, or its pick is not on the portal); else null.
   */
  String aiError;

  /** True when a BBMP login is stored on the server, so a report needs none from the reviewer. */
  boolean loginConfigured;
}
