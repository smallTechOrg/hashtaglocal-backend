package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.request.CreateQuizPromptRequest;
import org.smalltech.hashtaglocal_backend.model.request.QuizPromptRotationRequest;
import org.smalltech.hashtaglocal_backend.model.request.UpdateQuizPromptRequest;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptData;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptsOverviewData;
import org.smalltech.hashtaglocal_backend.model.response.QuizRejectionReasonData;
import org.smalltech.hashtaglocal_backend.service.QuizPromptService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Ops view of the quiz prompts and how each one performs. ADMIN only, under /admin. */
@RestController
@RequestMapping("/admin/quiz-prompts")
@Tag(
    name = "Admin — Quiz Prompts",
    description = "The prompts that write and check quizzes, and how each one has performed.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class QuizPromptAdminController {

  private final QuizPromptService quizPromptService;

  @GetMapping
  @Operation(
      summary = "Prompts dashboard",
      description =
          "Every generator prompt (newest version) with its results, ranked ones first; the best"
              + " prompt; and the evaluation prompt.")
  public ResponseEntity<NewAPIResponse<QuizPromptsOverviewData>> overview() {
    return ok(quizPromptService.overview());
  }

  @GetMapping("/{key}/versions")
  @Operation(summary = "Every version of a prompt, newest first")
  public ResponseEntity<NewAPIResponse<List<QuizPromptData>>> versions(@PathVariable String key) {
    return ok(quizPromptService.versions(key));
  }

  @GetMapping("/versions/{promptId}/rejections")
  @Operation(
      summary = "Why one prompt version's quizzes were rejected",
      description = "Counts per reason, split into rejected by the evaluator and by admins.")
  public ResponseEntity<NewAPIResponse<List<QuizRejectionReasonData>>> rejections(
      @PathVariable Long promptId) {
    return ok(quizPromptService.rejectionReasons(promptId));
  }

  @PostMapping
  @Operation(summary = "Create a generator prompt", description = "It joins the rotation at once.")
  public ResponseEntity<NewAPIResponse<QuizPromptData>> create(
      @Valid @RequestBody CreateQuizPromptRequest request,
      @AuthenticationPrincipal Long adminUserId) {
    return ok(
        quizPromptService.create(
            request.getName(), request.getPromptText(), request.getTopics(), adminUserId));
  }

  @PutMapping("/{key}")
  @Operation(
      summary = "Edit a prompt",
      description =
          "New text adds a new version with no results yet. A new name or topic list alone is"
              + " saved on the current version.")
  public ResponseEntity<NewAPIResponse<QuizPromptData>> update(
      @PathVariable String key,
      @Valid @RequestBody UpdateQuizPromptRequest request,
      @AuthenticationPrincipal Long adminUserId) {
    return ok(
        quizPromptService.update(
            key, request.getName(), request.getPromptText(), request.getTopics(), adminUserId));
  }

  @PutMapping("/{key}/rotation")
  @Operation(summary = "Add a generator prompt to the rotation or remove it")
  public ResponseEntity<NewAPIResponse<QuizPromptData>> rotation(
      @PathVariable String key, @Valid @RequestBody QuizPromptRotationRequest request) {
    return ok(quizPromptService.setRotation(key, request.getActive()));
  }

  @DeleteMapping("/{key}")
  @Operation(
      summary = "Delete a generator prompt",
      description =
          "Takes every version out of the rotation and off the dashboard. Its quizzes are kept and"
              + " still show which prompt wrote them.")
  public ResponseEntity<NewAPIResponse<Void>> delete(@PathVariable String key) {
    quizPromptService.delete(key);
    return ok(null);
  }

  private static <T> ResponseEntity<NewAPIResponse<T>> ok(T data) {
    return ResponseEntity.ok(NewAPIResponse.<T>builder().data(data).build());
  }
}
