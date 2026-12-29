package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.job.NewsJob;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.service.news.NewsException;
import org.smalltech.hashtaglocal_backend.service.news.NewsService;
import org.smalltech.hashtaglocal_backend.service.news.NewsSetupService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * News for the Ops Dashboard: review stories, and set up what is collected. All routes are under
 * {@code /admin/**}, so SecurityConfig restricts them to ROLE_ADMIN. Bodies are plain JSON (no
 * {@code data} wrapper), snake_case; errors are {@code {"message": …}}, and for a field that is
 * missing or too long {@code {"error": {"message": …, "errors": […]}}} like everywhere else.
 */
@RestController
@RequestMapping("/admin/news")
@Tag(name = "Admin — News", description = "Review news stories and set up what is collected.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class NewsAdminController {

  private final NewsService newsService;
  private final NewsSetupService setupService;
  private final NewsJob newsJob;

  @GetMapping("/stories")
  @Operation(
      summary = "List stories by status",
      description = "Newest first. PENDING leaves out stories whose last day has passed.")
  public NewsAdminData.StoryPage stories(
      @RequestParam(defaultValue = "PENDING") NewsStatus status,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "50") int size) {
    return newsService.list(status, page, size);
  }

  @PostMapping("/stories")
  @Operation(summary = "Add a story the search missed", description = "It is public at once.")
  public ResponseEntity<NewsAdminData.Story> add(
      @Valid @RequestBody NewsAdminInput.Story input, @AuthenticationPrincipal Long adminUserId) {
    return ResponseEntity.status(HttpStatus.CREATED).body(newsService.add(input, adminUserId));
  }

  @PutMapping("/stories/{id}")
  @Operation(summary = "Edit a story")
  public NewsAdminData.Story edit(
      @PathVariable Long id, @Valid @RequestBody NewsAdminInput.Story input) {
    return newsService.edit(id, input);
  }

  @PostMapping("/stories/{id}/approve")
  @Operation(
      summary = "Make a story public",
      description =
          "Also brings back a dropped or rejected one. 409 when something is missing or its last day"
              + " has passed.")
  public NewsAdminData.Story approve(
      @PathVariable Long id, @AuthenticationPrincipal Long adminUserId) {
    return newsService.approve(id, adminUserId);
  }

  @PostMapping("/stories/{id}/reject")
  @Operation(
      summary = "Reject a story, or take it out of the app",
      description = "The optional note teaches the filter.")
  public NewsAdminData.Story reject(
      @PathVariable Long id,
      @Valid @RequestBody(required = false) NewsAdminInput.Rejection input,
      @AuthenticationPrincipal Long adminUserId) {
    return newsService.reject(id, input == null ? null : input.note(), adminUserId);
  }

  @GetMapping("/channels")
  @Operation(summary = "List channels with their searches and last run")
  public List<NewsAdminData.Channel> channels() {
    return setupService.channels();
  }

  @PatchMapping("/channels/{id}")
  @Operation(
      summary = "Change a channel's brief, or turn it on or off",
      description = "Fields that are left out stay as they are.")
  public NewsAdminData.Channel updateChannel(
      @PathVariable Long id, @Valid @RequestBody NewsAdminInput.ChannelChange input) {
    return setupService.updateChannel(id, input);
  }

  @PostMapping("/channels/{id}/searches")
  @Operation(summary = "Add a search")
  public ResponseEntity<NewsAdminData.Search> addSearch(
      @PathVariable Long id, @Valid @RequestBody NewsAdminInput.Search input) {
    return ResponseEntity.status(HttpStatus.CREATED).body(setupService.addSearch(id, input));
  }

  @PatchMapping("/searches/{id}")
  @Operation(
      summary = "Change a search",
      description = "Fields that are left out stay as they are.")
  public NewsAdminData.Search updateSearch(
      @PathVariable Long id, @Valid @RequestBody NewsAdminInput.SearchChange input) {
    return setupService.updateSearch(id, input);
  }

  @DeleteMapping("/searches/{id}")
  @Operation(summary = "Delete a search", description = "The stories it found are kept.")
  public ResponseEntity<Void> deleteSearch(@PathVariable Long id) {
    setupService.deleteSearch(id);
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/sources")
  @Operation(summary = "List sources")
  public List<NewsAdminData.Source> sources() {
    return setupService.sources();
  }

  @PatchMapping("/sources/{id}")
  @Operation(
      summary = "Change a source",
      description =
          "show_in_app off takes its stories out of the app at once. Fields that are left out stay"
              + " as they are.")
  public ResponseEntity<Void> updateSource(
      @PathVariable Long id, @Valid @RequestBody NewsAdminInput.SourceChange input) {
    setupService.updateSource(id, input);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/run")
  @Operation(
      summary = "Collect news now",
      description =
          "Answers when the run is done, which can take many minutes. 409 when one is"
              + " already in progress.")
  public ResponseEntity<Map<String, Object>> run() {
    return newsJob.runNow()
        ? ResponseEntity.ok(Map.of("finished", true))
        : ResponseEntity.status(HttpStatus.CONFLICT)
            .body(Map.of("message", "News is already being collected; try again later"));
  }

  @ExceptionHandler(NewsException.class)
  ResponseEntity<Map<String, String>> failed(NewsException e) {
    return ResponseEntity.status(e.getStatus()).body(Map.of("message", e.getMessage()));
  }
}
