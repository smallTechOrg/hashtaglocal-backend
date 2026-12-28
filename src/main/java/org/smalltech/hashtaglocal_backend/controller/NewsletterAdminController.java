package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.service.NewsletterExportService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The #local newsletter's readers. All routes are under {@code /admin} and need the ADMIN role. */
@Slf4j
@RestController
@RequestMapping("/admin/newsletter")
@Tag(name = "Admin — Newsletter", description = "The users' addresses, for mail0's list import.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class NewsletterAdminController {

  private final NewsletterExportService newsletterExportService;

  @GetMapping(value = "/emails.csv", produces = "text/csv")
  @Operation(
      summary = "Download the users' email addresses",
      description =
          "One column, email. Leaves out users who asked for their account's deletion and Apple's"
              + " private relay addresses. mail0's import leaves out whoever unsubscribed.")
  public ResponseEntity<String> emails(@AuthenticationPrincipal Long adminUserId) {
    List<String> emails = newsletterExportService.emails();
    log.info("Newsletter addresses exported | admin id {} | {} rows", adminUserId, emails.size());
    StringBuilder csv = new StringBuilder("email\n");
    emails.forEach(email -> csv.append(email).append('\n'));
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"local-newsletter.csv\"")
        .body(csv.toString());
  }
}
