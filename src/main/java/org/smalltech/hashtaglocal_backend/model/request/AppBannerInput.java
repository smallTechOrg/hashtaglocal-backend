package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.smalltech.hashtaglocal_backend.model.BannerKind;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;

/**
 * Body of {@code POST /admin/banners} and {@code PUT /admin/banners/{id}} (snake_case on the wire).
 * {@code dismissible} defaults to true and {@code platform} to ALL. {@code show_update_button}
 * defaults to false; {@code button_label} is kept only when it is true. Times are ISO instants,
 * e.g. {@code 2026-12-20T17:30:00Z}; an empty {@code starts_at} means "when turned on", an empty
 * {@code ends_at} means "until turned off". {@code max_version} is exclusive: "1.0.24" = older than
 * 1.0.24.
 */
public record AppBannerInput(
    @NotNull(message = "kind is required") BannerKind kind,
    @NotBlank(message = "title is required") @Size(max = 80) String title,
    @NotBlank(message = "message is required") @Size(max = 300) String message,
    Boolean showUpdateButton,
    @Size(max = 30) String buttonLabel,
    Boolean dismissible,
    @Size(max = 50) String minVersion,
    @Size(max = 50) String maxVersion,
    BannerPlatform platform,
    Instant startsAt,
    Instant endsAt) {}
