package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.response.AdminKarmaTransactionPage;
import org.smalltech.hashtaglocal_backend.service.KarmaAdminService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Ops-portal karma log. All routes are under {@code /admin} and require the ADMIN role. */
@RestController
@RequestMapping("/admin/karma")
@Tag(name = "Admin — Karma", description = "Read-only log of karma transactions.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class KarmaAdminController {

  private final KarmaAdminService karmaAdminService;

  @GetMapping("/transactions")
  @Operation(
      summary = "List karma transactions",
      description = "Newest first, paged. Optionally only one user's (user_id).")
  public ResponseEntity<NewAPIResponse<AdminKarmaTransactionPage>> listTransactions(
      @RequestParam(name = "user_id", required = false) Long userId,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "50") int size) {
    return ResponseEntity.ok(
        NewAPIResponse.<AdminKarmaTransactionPage>builder()
            .data(karmaAdminService.list(userId, page, size))
            .build());
  }
}
