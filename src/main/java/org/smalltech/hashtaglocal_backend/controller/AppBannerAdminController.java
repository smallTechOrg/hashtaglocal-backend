package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerInput;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerOrderRequest;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerPublishRequest;
import org.smalltech.hashtaglocal_backend.model.response.AppBannerData;
import org.smalltech.hashtaglocal_backend.model.response.BannerReachData;
import org.smalltech.hashtaglocal_backend.service.AppBannerService;
import org.smalltech.hashtaglocal_backend.service.AppBannerService.BannerNotFoundException;
import org.smalltech.hashtaglocal_backend.service.AppBannerService.BannerStateException;
import org.smalltech.hashtaglocal_backend.service.AppBannerService.InvalidBannerException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * In-app banners for the Ops Dashboard (Notification → In-app banners). All routes are under {@code
 * /admin/**}, so SecurityConfig restricts them to ROLE_ADMIN.
 *
 * <p>Bodies are plain JSON (no {@code data} wrapper), snake_case like the rest of the API. Errors
 * are {@code {"message": …}}: 400 invalid banner, 404 unknown banner, 409 not allowed in its state.
 */
@RestController
@RequestMapping("/admin/banners")
@Tag(name = "Admin — Banners", description = "Write, publish and turn off in-app banners.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class AppBannerAdminController {

  private final AppBannerService service;

  @GetMapping
  @Operation(summary = "List banners", description = "Newest first, with state and event counts.")
  public List<AppBannerData> list() {
    return service.list();
  }

  @PostMapping
  @Operation(summary = "Save a new banner as a draft")
  public ResponseEntity<AppBannerData> create(
      @Valid @RequestBody AppBannerInput input, @AuthenticationPrincipal Long adminUserId) {
    return ResponseEntity.status(HttpStatus.CREATED).body(service.create(input, adminUserId));
  }

  @PutMapping("/{id}")
  @Operation(summary = "Edit a banner", description = "409 when it has ended.")
  public AppBannerData update(@PathVariable Long id, @Valid @RequestBody AppBannerInput input) {
    return service.update(id, input);
  }

  @DeleteMapping("/{id}")
  @Operation(summary = "Delete a draft", description = "409 for a published banner.")
  public ResponseEntity<Void> delete(@PathVariable Long id) {
    service.delete(id);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{id}/publish")
  @Operation(
      summary = "Publish a draft",
      description =
          "show_first true puts it ahead of the other live and scheduled banners; otherwise it"
              + " goes after them. An empty starts_at becomes now.")
  public AppBannerData publish(
      @PathVariable Long id, @RequestBody(required = false) AppBannerPublishRequest request) {
    boolean showFirst = request != null && Boolean.TRUE.equals(request.showFirst());
    return service.publish(id, showFirst);
  }

  @PostMapping("/{id}/end")
  @Operation(summary = "Turn a banner off", description = "The app stops showing it.")
  public AppBannerData end(@PathVariable Long id) {
    return service.end(id);
  }

  @PutMapping("/order")
  @Operation(
      summary = "Set the order banners show in",
      description = "ids: the banner to show first first. Returns the whole list.")
  public List<AppBannerData> reorder(@Valid @RequestBody AppBannerOrderRequest request) {
    return service.reorder(request.ids());
  }

  @GetMapping("/reach")
  @Operation(
      summary = "How many users a banner would reach",
      description = "From the app version and platform each user's phone last reported.")
  public BannerReachData reach(
      @RequestParam(name = "min_version", required = false) String minVersion,
      @RequestParam(name = "max_version", required = false) String maxVersion,
      @RequestParam(required = false) BannerPlatform platform) {
    return service.reach(minVersion, maxVersion, platform);
  }

  // ---------------------------------------------------------------------------

  @ExceptionHandler(BannerNotFoundException.class)
  ResponseEntity<Map<String, String>> notFound(BannerNotFoundException e) {
    return message(HttpStatus.NOT_FOUND, e.getMessage());
  }

  @ExceptionHandler(InvalidBannerException.class)
  ResponseEntity<Map<String, String>> invalid(InvalidBannerException e) {
    return message(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(BannerStateException.class)
  ResponseEntity<Map<String, String>> state(BannerStateException e) {
    return message(HttpStatus.CONFLICT, e.getMessage());
  }

  private static ResponseEntity<Map<String, String>> message(HttpStatus status, String text) {
    return ResponseEntity.status(status).body(Map.of("message", text));
  }
}
