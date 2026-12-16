package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotNull;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;

/** Body of {@code POST /api/v1/banners/{id}/event}: SEEN, DISMISSED or CLICKED. */
public record AppBannerEventRequest(
    @NotNull(message = "event is required") BannerEventType event) {}
