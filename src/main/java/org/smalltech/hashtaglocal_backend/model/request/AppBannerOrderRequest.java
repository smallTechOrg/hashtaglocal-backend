package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;

/** Body of {@code PUT /admin/banners/order}: banner ids, the one to show first first. */
public record AppBannerOrderRequest(@NotEmpty(message = "ids is required") List<Long> ids) {}
