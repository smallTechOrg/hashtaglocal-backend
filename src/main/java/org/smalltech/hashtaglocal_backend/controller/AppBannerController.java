package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.response.ActiveBannerData;
import org.smalltech.hashtaglocal_backend.service.AppBannerService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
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
}
