package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.request.ComplaintChannelInput;
import org.smalltech.hashtaglocal_backend.model.response.ComplaintChannelData;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.ChannelNotFoundException;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.DuplicateChannelException;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.InvalidChannelException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Complaint channels for the Ops Dashboard: each city's WhatsApp number (and later X handle or
 * email) that the issue page offers. Under {@code /admin/**}, so SecurityConfig restricts it to
 * ROLE_ADMIN.
 *
 * <p>Bodies are plain JSON (no {@code data} wrapper), snake_case like the rest of the API. Errors
 * are {@code {"message": …}} for every failure, including missing fields and an unknown platform:
 * 400 invalid channel (unknown city, bad number, missing field), 404 unknown channel, 409 the city
 * already has that number, handle or email.
 */
@RestController
@RequestMapping("/admin/complaint-channels")
@Tag(name = "Admin — Complaint channels", description = "Where each city takes complaints.")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class ComplaintChannelAdminController {

  private final ComplaintChannelService service;

  @GetMapping
  @Operation(summary = "List channels", description = "By city name, then platform.")
  public List<ComplaintChannelData> list() {
    return service.list();
  }

  @PostMapping
  @Operation(summary = "Add a channel")
  public ResponseEntity<ComplaintChannelData> create(
      @Valid @RequestBody ComplaintChannelInput input) {
    return ResponseEntity.status(HttpStatus.CREATED).body(service.create(input));
  }

  @PutMapping("/{id}")
  @Operation(summary = "Edit a channel")
  public ComplaintChannelData update(
      @PathVariable Long id, @Valid @RequestBody ComplaintChannelInput input) {
    return service.update(id, input);
  }

  @DeleteMapping("/{id}")
  @Operation(summary = "Delete a channel")
  public ResponseEntity<Void> delete(@PathVariable Long id) {
    service.delete(id);
    return ResponseEntity.noContent().build();
  }

  // ---------------------------------------------------------------------------

  @ExceptionHandler(ChannelNotFoundException.class)
  ResponseEntity<Map<String, String>> notFound(ChannelNotFoundException e) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", e.getMessage()));
  }

  @ExceptionHandler(InvalidChannelException.class)
  ResponseEntity<Map<String, String>> invalid(InvalidChannelException e) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", e.getMessage()));
  }

  @ExceptionHandler(DuplicateChannelException.class)
  ResponseEntity<Map<String, String>> duplicate(DuplicateChannelException e) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
  }

  /**
   * A missing or too-long field. Handled here rather than by the global handler, so the message
   * names the field ("address is required") in the same {@code {"message"}} shape as the rest.
   */
  @ExceptionHandler(MethodArgumentNotValidException.class)
  ResponseEntity<Map<String, String>> fieldErrors(MethodArgumentNotValidException e) {
    String message =
        e.getBindingResult().getFieldErrors().stream()
            .map(
                err -> {
                  // Fields as they are on the wire: localityHashtag -> locality_hashtag.
                  String field = err.getField().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
                  String text =
                      err.getDefaultMessage() == null ? "is invalid" : err.getDefaultMessage();
                  return text.startsWith(field) ? text : field + " " + text;
                })
            .distinct()
            .collect(Collectors.joining("; "));
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .body(Map.of("message", message.isEmpty() ? "Invalid channel" : message));
  }

  /** Unreadable JSON, or a platform that isn't WHATSAPP, TWITTER or EMAIL. */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
    String message =
        e.getMessage() != null && e.getMessage().contains("ComplaintPlatform")
            ? "platform must be WHATSAPP, TWITTER or EMAIL"
            : "The request body is not valid JSON";
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", message));
  }
}
