package org.smalltech.hashtaglocal_backend.model.response;

import java.time.Instant;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.enums.BannerKind;

/**
 * A banner as the app gets it: only what it needs to draw it (snake_case on the wire). {@code
 * startsAt} tells one showing from the next: turning a banner off and on again gives it a new
 * start, so a phone that closed the earlier showing shows it again.
 */
public record ActiveBannerData(
    Long id,
    BannerKind kind,
    String title,
    String message,
    boolean showUpdateButton,
    String buttonLabel,
    boolean dismissible,
    Instant startsAt) {

  public static ActiveBannerData from(AppBannerEntity b) {
    return new ActiveBannerData(
        b.getId(),
        b.getKind(),
        b.getTitle(),
        b.getMessage(),
        b.isShowUpdateButton(),
        b.getButtonLabel(),
        b.isDismissible(),
        b.getStartsAt());
  }
}
