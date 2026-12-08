package org.smalltech.hashtaglocal_backend.model.response;

import java.time.LocalDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Data;
import org.smalltech.hashtaglocal_backend.model.GovPortalData;
import org.smalltech.hashtaglocal_backend.model.Media;

/**
 * Response payload for a single issue action returned by the admin queue endpoint.
 *
 * <p>Provides enough context for an admin to understand what action requires review without needing
 * to fetch the full issue.
 */
@Data
@Builder
public class IssueActionAdminResponseData {

  /** ID of the action record. Use this as the {@code actionId} in approve/reject calls. */
  private Long actionId;

  /** ID of the issue this action belongs to. */
  private Long issueId;

  /** ID of the user who submitted the action. Used to fetch user summary stats. */
  private Long submittedByUserId;

  /** Username of the user who submitted the action. */
  private String submittedByUsername;

  /** The type of action: REPORT, VERIFY, or RESOLVE. */
  private String action;

  /** Current approval status (always PENDING for items in the queue). */
  private String approvalStatus;

  /** When the action was submitted. */
  private LocalDateTime createdAt;

  /** When the action was reviewed by an admin (null if still pending). */
  private LocalDateTime approvedAt;

  /** Username of the admin who reviewed this action (null if still pending). */
  private String approvedByUsername;

  /**
   * The media submitted with this specific action (e.g. the verification or resolution photo).
   * {@code null} when the action carries no media. Distinct from the issue's {@code media_urls},
   * which aggregates media across all of the issue's actions.
   */
  private Media media;

  /**
   * The issue's complaints filed on a gov portal, oldest first; empty when it has none. Only the
   * history endpoint fills it, so the Ops History list can show each issue's BBMP state.
   */
  private List<GovPortalData> govPortalData;
}
