package org.smalltech.hashtaglocal_backend.model.response;

import java.time.Instant;
import java.time.LocalDateTime;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.enums.BannerKind;
import org.smalltech.hashtaglocal_backend.model.enums.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.enums.BannerState;

/**
 * A banner as the admin API returns it (snake_case on the wire). {@code state} is {@code active}
 * combined with the time window right now.
 */
public record AppBannerData(
    Long id,
    BannerKind kind,
    String title,
    String message,
    boolean showUpdateButton,
    String buttonLabel,
    boolean dismissible,
    String minVersion,
    String maxVersion,
    BannerPlatform platform,
    Instant startsAt,
    Instant endsAt,
    boolean isActive,
    BannerState state,
    LocalDateTime createdAt,
    LocalDateTime updatedAt) {

  public static AppBannerData from(AppBannerEntity b, Instant now) {
    return new AppBannerData(
        b.getId(),
        b.getKind(),
        b.getTitle(),
        b.getMessage(),
        b.isShowUpdateButton(),
        b.getButtonLabel(),
        b.isDismissible(),
        b.getMinVersion(),
        b.getMaxVersion(),
        b.getPlatform(),
        b.getStartsAt(),
        b.getEndsAt(),
        b.isActive(),
        b.stateAt(now),
        b.getCreatedAt(),
        b.getUpdatedAt());
  }
}
