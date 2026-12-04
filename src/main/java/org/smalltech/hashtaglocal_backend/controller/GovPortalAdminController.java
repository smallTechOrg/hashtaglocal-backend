package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.dto.BbmpReportDraftDTO;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.service.bbmp.BbmpReportDraftService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Helps the Ops Review page report issues to the government portal (BBMP, Bengaluru only). The
 * report itself is {@code POST /api/v1/portal/report_issue} ({@link ComplaintController}). All
 * routes are under {@code /admin/portal}, so the {@code /admin/**} rule in SecurityConfig restricts
 * them to ROLE_ADMIN.
 */
@RestController
@RequestMapping("/admin/portal")
@Tag(name = "Admin — Gov portal", description = "Drafts of government portal complaints.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class GovPortalAdminController {

  private final BbmpReportDraftService draftService;

  @GetMapping("/report_issue/draft")
  @Operation(
      summary = "Draft a BBMP complaint for an issue",
      description =
          "The AI (router0) picks the portal category and sub-category from the issue's photos"
              + " and text, and writes a description when the issue has none the portal accepts"
              + " (letters and spaces only). Nothing is filed. When the AI is off or its pick is"
              + " not on the portal, category and sub_category are null and ai_error says why."
              + " login_configured tells whether a BBMP login is stored on the server.")
  public ResponseEntity<NewAPIResponse<BbmpReportDraftDTO>> draft(
      @RequestParam("issue_id") Long issueId) {
    return ResponseEntity.ok(
        NewAPIResponse.<BbmpReportDraftDTO>builder().data(draftService.draft(issueId)).build());
  }
}
