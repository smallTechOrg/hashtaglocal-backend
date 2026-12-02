package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.request.AiModelInput;
import org.smalltech.hashtaglocal_backend.model.response.AiConnectionTestData;
import org.smalltech.hashtaglocal_backend.model.response.AiProviderData;
import org.smalltech.hashtaglocal_backend.service.AiProviderService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The AI connection every AI feature uses: always router0. The key is read-only (Secret Manager);
 * the model can be tested and changed here. All routes are under {@code /admin/ai-provider}, so the
 * {@code /admin/**} rule in SecurityConfig restricts them to ROLE_ADMIN. No route ever returns the
 * API key.
 */
@RestController
@RequestMapping("/admin/ai-provider")
@Tag(
    name = "Admin — AI Provider",
    description =
        "The router0 endpoint and model every AI feature uses, a connection test, and changing the"
            + " model.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class AiProviderAdminController {

  private final AiProviderService service;

  @GetMapping
  @Operation(
      summary = "Current AI connection",
      description =
          "router0's endpoint, the model in use and where it comes from (model_source: database"
              + " when set here, env for ROUTER0_MODEL), recent model changes, and configured=false"
              + " when no router0 key is set (AI is off). Never returns the key.")
  public ResponseEntity<NewAPIResponse<AiProviderData>> get() {
    return ok(service.get());
  }

  @PostMapping("/test")
  @Operation(
      summary = "Test the AI connection",
      description =
          "One minimal call to router0, with the body's model or, with no body, the current one."
              + " On failure the message carries router0's error (e.g. model_not_found).")
  public ResponseEntity<NewAPIResponse<AiConnectionTestData>> test(
      @Valid @RequestBody(required = false) AiModelInput input) {
    return ok(service.test(input == null ? null : input.model()));
  }

  @PutMapping("/model")
  @Operation(
      summary = "Change the AI model",
      description =
          "Makes one test call with the model first; saves it only if that works (else 422"
              + " AI_MODEL_REJECTED with router0's error). Takes effect within 30 seconds on every"
              + " instance, no redeploy. Recorded with the admin's user id.")
  public ResponseEntity<NewAPIResponse<AiProviderData>> setModel(
      @Valid @RequestBody AiModelInput input, @AuthenticationPrincipal Long adminUserId) {
    return ok(service.setModel(input.model(), adminUserId));
  }

  @DeleteMapping("/model")
  @Operation(
      summary = "Use the server default model",
      description = "Clears the model set here, so ROUTER0_MODEL is used again. Recorded.")
  public ResponseEntity<NewAPIResponse<AiProviderData>> useServerDefault(
      @AuthenticationPrincipal Long adminUserId) {
    return ok(service.useServerDefault(adminUserId));
  }

  @GetMapping("/models")
  @Operation(
      summary = "Models router0 offers",
      description =
          "The model ids router0's /v1/models lists for this key, as suggestions. Empty when"
              + " unavailable; any id can still be tested.")
  public ResponseEntity<NewAPIResponse<List<String>>> models() {
    return ok(service.availableModels());
  }

  private static <T> ResponseEntity<NewAPIResponse<T>> ok(T data) {
    return ResponseEntity.ok(NewAPIResponse.<T>builder().data(data).build());
  }
}
