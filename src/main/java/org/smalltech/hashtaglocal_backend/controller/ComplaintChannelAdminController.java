package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.request.ComplaintChannelInput;
import org.smalltech.hashtaglocal_backend.model.response.ComplaintChannelData;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.ChannelNotFoundException;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.InvalidChannelException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
 * are {@code {"message": …}}: 400 invalid channel (unknown city, bad number, the city already has
 * that address), 404 unknown channel.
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
}
