package org.smalltech.hashtaglocal_backend.model.response;

import java.time.Instant;
import java.time.LocalDateTime;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerKind;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.BannerState;
import org.smalltech.hashtaglocal_backend.model.BannerStatus;

/**
 * A banner as the admin API returns it (snake_case on the wire). {@code state} is the status
 * combined with the time window right now; the counts are app events (seen counts each phone once
 * per banner).
 */
public record AppBannerData(
    Long id,
    BannerKind kind,
    String title,
    String message,
    String buttonLabel,
    String buttonUrl,
    boolean dismissible,
    String minVersion,
    String maxVersion,
    BannerPlatform platform,
    Instant startsAt,
    Instant endsAt,
    int displayOrder,
    BannerStatus status,
    BannerState state,
    long seenCount,
    long dismissedCount,
    long clickedCount,
    LocalDateTime createdAt,
    LocalDateTime updatedAt) {

  public static AppBannerData from(
      AppBannerEntity b, Instant now, long seen, long dismissed, long clicked) {
    return new AppBannerData(
        b.getId(),
        b.getKind(),
        b.getTitle(),
        b.getMessage(),
        b.getButtonLabel(),
        b.getButtonUrl(),
        b.isDismissible(),
        b.getMinVersion(),
        b.getMaxVersion(),
        b.getPlatform(),
        b.getStartsAt(),
        b.getEndsAt(),
        b.getDisplayOrder(),
        b.getStatus(),
        b.stateAt(now),
        seen,
        dismissed,
        clicked,
        b.getCreatedAt(),
        b.getUpdatedAt());
  }
}
