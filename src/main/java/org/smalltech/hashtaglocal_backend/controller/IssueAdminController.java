package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.GovPortalData;
import org.smalltech.hashtaglocal_backend.model.IssueActionApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.Media;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.UserSummaryModel;
import org.smalltech.hashtaglocal_backend.model.response.IssueActionAdminResponseData;
import org.smalltech.hashtaglocal_backend.model.response.IssueActionResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.smalltech.hashtaglocal_backend.service.GetProfileService;
import org.smalltech.hashtaglocal_backend.service.IssueActionAdminService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin endpoints for reviewing issue action submissions.
 *
 * <p>All routes under {@code /admin} require the caller to be authenticated as a user with the
 * {@code ADMIN} role.
 *
 * <h2>Approval state machine</h2>
 *
 * <ul>
 *   <li><b>REPORT approved</b> → issue transitions {@code ONHOLD → OPEN}
 *   <li><b>REPORT rejected</b> → issue transitions {@code ONHOLD → REJECTED}
 *   <li><b>VERIFY approved</b> → action marked {@code APPROVED}, linked media approved, verifyCount
 *       incremented
 *   <li><b>VERIFY rejected</b> → action and linked media marked {@code REJECTED}; issue unchanged
 *   <li><b>RESOLVE approved</b> → issue transitions {@code PENDING → RESOLVED}
 *   <li><b>RESOLVE rejected</b> → issue reverts {@code PENDING → OPEN}
 * </ul>
 */
@RestController
@RequestMapping("/admin")
@Tag(
    name = "Admin — Issue Actions",
    description = "Admin APIs for approving and rejecting issue action submissions.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class IssueAdminController {

  private final IssueActionAdminService issueActionAdminService;
  private final GetProfileService getProfileService;
  private final UserRepository userRepository;
  private final GCSService gcsService;

  /** Builds signed URLs for the media attached to this specific action, or null if none. */
  private Media toActionMedia(IssueActionEntity action) {
    MediaEntity media = action.getMedia();
    if (media == null || media.getUrl() == null) {
      return null;
    }
    return Media.builder()
        .type(media.getType() != null ? media.getType().name().toLowerCase() : null)
        .url(gcsService.generateOptimisedUrl(media.getUrl()))
        .urlThumbnail(gcsService.generateThumbnailUrl(media.getUrl()))
        .description(media.getDescription())
        .createdAt(media.getCreatedAt())
        .build();
  }

  /**
   * Returns all issue actions currently awaiting admin review, ordered oldest-first.
   *
   * <p>Admins should process this queue in order to move issues through their lifecycle.
   */
  @GetMapping("/issue-action/pending")
  @Operation(
      summary = "List pending issue actions",
      description =
          "Returns all REPORT, VERIFY, and RESOLVE actions that are awaiting admin approval,"
              + " ordered by submission time (oldest first).")
  public ResponseEntity<NewAPIResponse<List<IssueActionAdminResponseData>>> getPendingActions() {
    List<IssueActionAdminResponseData> items =
        issueActionAdminService.getPendingActions().stream()
            .map(
                action ->
                    IssueActionAdminResponseData.builder()
                        .actionId(action.getId())
                        .issueId(
                            action.getIssueEntity() != null
                                ? action.getIssueEntity().getId()
                                : null)
                        .submittedByUserId(
                            action.getUserEntity() != null ? action.getUserEntity().getId() : null)
                        .submittedByUsername(
                            action.getUserEntity() != null
                                ? action.getUserEntity().getUsername()
                                : null)
                        .action(action.getAction().name())
                        .approvalStatus(action.getApprovalStatus().name())
                        .createdAt(action.getCreatedAt())
                        .media(toActionMedia(action))
                        .build())
            .toList();

    return ResponseEntity.ok(
        NewAPIResponse.<List<IssueActionAdminResponseData>>builder().data(items).build());
  }

  /**
   * Approves a pending issue action and applies the corresponding status transition.
   *
   * @param actionId the ID of the action to approve
   * @param adminUserId the authenticated admin's user ID (injected from the security context)
   */
  @PutMapping("/issue-action/{actionId}/approve")
  @Operation(
      summary = "Approve an issue action",
      description =
          "Approves a pending issue action. Effect depends on the action type: "
              + "REPORT → OPEN, VERIFY → verifyCount++, RESOLVE → RESOLVED.")
  public ResponseEntity<NewAPIResponse<IssueActionResponseData>> approveAction(
      @PathVariable Long actionId, @AuthenticationPrincipal Long adminUserId) {

    Long issueId =
        issueActionAdminService.handleApproval(
            actionId, adminUserId, IssueActionApprovalStatus.APPROVED);

    return ResponseEntity.ok(
        NewAPIResponse.<IssueActionResponseData>builder()
            .data(IssueActionResponseData.builder().issueId(issueId).build())
            .build());
  }

  /**
   * Rejects a pending issue action and reverts or blocks the corresponding status transition.
   *
   * @param actionId the ID of the action to reject
   * @param adminUserId the authenticated admin's user ID (injected from the security context)
   */
  @PutMapping("/issue-action/{actionId}/reject")
  @Operation(
      summary = "Reject an issue action",
      description =
          "Rejects a pending issue action. Effect depends on the action type: "
              + "REPORT → REJECTED, VERIFY → action discarded, RESOLVE → revert to OPEN.")
  public ResponseEntity<NewAPIResponse<IssueActionResponseData>> rejectAction(
      @PathVariable Long actionId, @AuthenticationPrincipal Long adminUserId) {

    Long issueId =
        issueActionAdminService.handleApproval(
            actionId, adminUserId, IssueActionApprovalStatus.REJECTED);

    return ResponseEntity.ok(
        NewAPIResponse.<IssueActionResponseData>builder()
            .data(IssueActionResponseData.builder().issueId(issueId).build())
            .build());
  }

  /** Returns all recently reviewed (APPROVED or REJECTED) actions, ordered newest-first. */
  @GetMapping("/issue-action/history")
  @Operation(
      summary = "List recently reviewed issue actions",
      description =
          "Returns all APPROVED and REJECTED actions ordered by review time (newest first),"
              + " each with its issue's gov portal complaints (gov_portal_data, oldest first).")
  public ResponseEntity<NewAPIResponse<List<IssueActionAdminResponseData>>> getRecentActions() {
    List<IssueActionEntity> actions = issueActionAdminService.getRecentlyReviewedActions();
    Map<Long, List<GovPortalData>> govPortalData =
        issueActionAdminService.getGovPortalData(
            actions.stream()
                .map(IssueActionEntity::getIssueEntity)
                .filter(Objects::nonNull)
                .map(issue -> issue.getId())
                .toList());
    List<IssueActionAdminResponseData> items =
        actions.stream()
            .map(
                action ->
                    IssueActionAdminResponseData.builder()
                        .actionId(action.getId())
                        .issueId(
                            action.getIssueEntity() != null
                                ? action.getIssueEntity().getId()
                                : null)
                        .submittedByUserId(
                            action.getUserEntity() != null ? action.getUserEntity().getId() : null)
                        .submittedByUsername(
                            action.getUserEntity() != null
                                ? action.getUserEntity().getUsername()
                                : null)
                        .action(action.getAction().name())
                        .approvalStatus(action.getApprovalStatus().name())
                        .createdAt(action.getCreatedAt())
                        .approvedAt(action.getApprovedAt())
                        .approvedByUsername(
                            action.getApprovedByUser() != null
                                ? action.getApprovedByUser().getUsername()
                                : null)
                        .media(toActionMedia(action))
                        .govPortalData(
                            action.getIssueEntity() != null
                                ? govPortalData.getOrDefault(
                                    action.getIssueEntity().getId(), List.of())
                                : List.of())
                        .build())
            .toList();

    return ResponseEntity.ok(
        NewAPIResponse.<List<IssueActionAdminResponseData>>builder().data(items).build());
  }

  /**
   * Returns a summary of a user's issue activity — total issues, status breakdown, and contribution
   * counts. Used by the ops portal to give reviewers context about the submitter.
   *
   * @param userId the ID of the user to look up
   */
  @GetMapping("/user/{userId}/summary")
  @Operation(
      summary = "Get user summary",
      description =
          "Returns issue count breakdown for the given user: "
              + "total, onhold, open, resolved, verify contributions, resolve contributions.")
  public ResponseEntity<NewAPIResponse<UserSummaryModel>> getUserSummary(
      @PathVariable Long userId) {

    // Verify user exists
    var userOpt = userRepository.findById(userId);
    if (userOpt.isEmpty()) {
      return ResponseEntity.notFound().build();
    }

    UserSummaryModel summary = getProfileService.buildUserSummary(userOpt.get());
    return ResponseEntity.ok(NewAPIResponse.<UserSummaryModel>builder().data(summary).build());
  }
}
