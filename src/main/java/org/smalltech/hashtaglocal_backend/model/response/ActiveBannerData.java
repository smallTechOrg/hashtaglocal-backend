package org.smalltech.hashtaglocal_backend.model.response;

import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerKind;

/** A banner as the app gets it: only what it needs to draw it (snake_case on the wire). */
public record ActiveBannerData(
    Long id,
    BannerKind kind,
    String title,
    String message,
    String buttonLabel,
    boolean dismissible) {

  public static ActiveBannerData from(AppBannerEntity b) {
    return new ActiveBannerData(
        b.getId(),
        b.getKind(),
        b.getTitle(),
        b.getMessage(),
        b.getButtonLabel(),
        b.isDismissible());
  }
}
