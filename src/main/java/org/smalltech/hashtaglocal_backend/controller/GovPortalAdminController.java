package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.dto.LinkComplaintRequestDTO;
import org.smalltech.hashtaglocal_backend.dto.PortalReportDraftDTO;
import org.smalltech.hashtaglocal_backend.dto.ReportComplaintResponseDTO;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.service.PortalComplaintReportingService;
import org.smalltech.hashtaglocal_backend.service.bbmp.BbmpReportDraftService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Helps the Ops pages report issues to the government portal (BBMP, Bengaluru only), and link
 * complaints filed there by hand. The report itself is {@code POST /api/v1/portal/report_issue}
 * ({@link ComplaintController}). All routes are under {@code /admin/portal}, so the {@code
 * /admin/**} rule in SecurityConfig restricts them to ROLE_ADMIN.
 */
@RestController
@RequestMapping("/admin/portal")
@Tag(name = "Admin — Gov portal", description = "Drafts of government portal complaints.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class GovPortalAdminController {

  private final BbmpReportDraftService draftService;
  private final PortalComplaintReportingService reportingService;

  @GetMapping("/report_issue/draft")
  @Operation(
      summary = "Draft a gov portal complaint for an issue",
      description =
          "portal names the portal the issue goes to, and so the shape of draft: each portal has"
              + " its own form. Today it is always SMARTONEBLR, whose draft has category,"
              + " sub_category and description. The AI (router0) picks the category and"
              + " sub-category from the issue's photos and text, and writes a description when"
              + " the issue has none the portal accepts (letters and spaces only). Nothing is"
              + " filed. The draft fails with the usual error body when the AI is off (503"
              + " AI_UNAVAILABLE), or fails, gives no usable answer, or picks a category or"
              + " sub-category that is not on the portal's list (502 AI_PROVIDER_ERROR).")
  public ResponseEntity<NewAPIResponse<PortalReportDraftDTO>> draft(
      @RequestParam("issue_id") Long issueId) {
    return ResponseEntity.ok(
        NewAPIResponse.<PortalReportDraftDTO>builder().data(draftService.draft(issueId)).build());
  }

  @PostMapping("/complaints")
  @Operation(
      summary = "Link a complaint filed by hand to an issue",
      description =
          "For a complaint filed on the portal outside Ops (by hand, or through another"
              + " environment): stores its number against the issue, so the issue shows it and the"
              + " tracking job reads its status like a complaint Ops filed. Nothing is sent to the"
              + " portal. Linking a number the issue already has changes nothing. Returns the"
              + " tracking id.")
  public ResponseEntity<NewAPIResponse<ReportComplaintResponseDTO>> linkComplaint(
      @RequestParam("issue_id") Long issueId,
      @AuthenticationPrincipal Long adminUserId,
      @Valid @RequestBody LinkComplaintRequestDTO request) {
    return ResponseEntity.ok(
        NewAPIResponse.<ReportComplaintResponseDTO>builder()
            .data(reportingService.linkComplaint(issueId, adminUserId, request))
            .build());
  }
}
