package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerEventRequest;
import org.smalltech.hashtaglocal_backend.model.response.ActiveBannerData;
import org.smalltech.hashtaglocal_backend.service.AppBannerService;
import org.smalltech.hashtaglocal_backend.service.AppBannerService.BannerNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** In-app banners for the mobile app. Public: the app asks before sign-in too. */
@RestController
@RequestMapping("/api/v1/banners")
@Tag(name = "Banners", description = "Messages shown at the top of the app's main tabs.")
@RequiredArgsConstructor
public class AppBannerController {

  private final AppBannerService service;

  @GetMapping("/active")
  @Operation(
      summary = "The banner to show now",
      description =
          "The active banner when it is live for this app version (e.g. 1.0.24) and platform"
              + " (android / ios); data is null when there is none. A banner limited to some"
              + " versions is left out when version is missing.")
  public ResponseEntity<NewAPIResponse<ActiveBannerData>> active(
      @RequestParam(required = false) String version,
      @RequestParam(required = false) String platform) {
    return ResponseEntity.ok(
        NewAPIResponse.<ActiveBannerData>builder()
            .data(service.active(version, platform).orElse(null))
            .build());
  }

  @PostMapping("/{id}/event")
  @Operation(
      summary = "Record what the user did with a banner",
      description = "SEEN (once per phone), DISMISSED or CLICKED. 204; 404 for an unknown banner.")
  public ResponseEntity<Void> event(
      @PathVariable Long id, @Valid @RequestBody AppBannerEventRequest request) {
    service.recordEvent(id, request.event());
    return ResponseEntity.noContent().build();
  }

  @ExceptionHandler(BannerNotFoundException.class)
  ResponseEntity<Map<String, String>> notFound(BannerNotFoundException e) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", e.getMessage()));
  }
}
