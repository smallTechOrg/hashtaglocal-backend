package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.smalltech.hashtaglocal_backend.model.enums.BannerKind;
import org.smalltech.hashtaglocal_backend.model.enums.BannerPlatform;

/**
 * Body of {@code POST /admin/banners} and {@code PUT /admin/banners/{id}} (snake_case on the wire).
 * {@code dismissible} defaults to true and {@code platform} to ALL. {@code show_update_button}
 * defaults to false; {@code button_label} is kept only when it is true. Times are ISO instants,
 * e.g. {@code 2026-12-20T17:30:00Z}; an empty {@code starts_at} means "when turned on", an empty
 * {@code ends_at} means "until turned off". {@code max_version} is exclusive: "1.0.24" = older than
 * 1.0.24. A version is numbers separated by dots (1.0.24); anything else is a 400.
 */
public record AppBannerInput(
    @NotNull(message = "kind is required") BannerKind kind,
    @NotBlank(message = "title is required") @Size(max = 80) String title,
    @NotBlank(message = "message is required") @Size(max = 300) String message,
    Boolean showUpdateButton,
    @Size(max = 30) String buttonLabel,
    Boolean dismissible,
    @Size(max = 50) @Pattern(regexp = VERSION, message = "min_version must look like 1.0.24")
        String minVersion,
    @Size(max = 50) @Pattern(regexp = VERSION, message = "max_version must look like 1.0.24")
        String maxVersion,
    BannerPlatform platform,
    Instant startsAt,
    Instant endsAt) {

  /** Numbers separated by dots (1, 1.0, 1.0.24); empty means no limit. */
  private static final String VERSION = "^\\s*(\\d+(\\.\\d+){0,3})?\\s*$";
}
