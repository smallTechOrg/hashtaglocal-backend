package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.response.AiConnectionTestData;
import org.smalltech.hashtaglocal_backend.model.response.AiProviderData;
import org.smalltech.hashtaglocal_backend.service.AiProviderService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The AI connection every AI feature uses: always router0, read-only. All routes are under {@code
 * /admin/ai-provider}, so the {@code /admin/**} rule in SecurityConfig restricts them to
 * ROLE_ADMIN. No route ever returns the API key.
 */
@RestController
@RequestMapping("/admin/ai-provider")
@Tag(
    name = "Admin — AI Provider",
    description = "The router0 endpoint and model every AI feature uses, and a connection test.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class AiProviderAdminController {

  private final AiProviderService service;

  @GetMapping
  @Operation(
      summary = "Current AI connection",
      description =
          "router0's endpoint and model, and configured=false when no router0 key is set (AI is"
              + " off). Never returns the key.")
  public ResponseEntity<NewAPIResponse<AiProviderData>> get() {
    return ok(service.get());
  }

  @PostMapping("/test")
  @Operation(summary = "Test the AI connection", description = "One minimal call to router0.")
  public ResponseEntity<NewAPIResponse<AiConnectionTestData>> test() {
    return ok(service.test());
  }

  private static <T> ResponseEntity<NewAPIResponse<T>> ok(T data) {
    return ResponseEntity.ok(NewAPIResponse.<T>builder().data(data).build());
  }
}
