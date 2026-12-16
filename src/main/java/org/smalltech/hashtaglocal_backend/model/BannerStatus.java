package org.smalltech.hashtaglocal_backend.model;

/**
 * Where a banner is in its life. A PUBLISHED banner shows only between its starts_at and ends_at;
 * the admin API reports that as {@link BannerState}.
 */
public enum BannerStatus {
  DRAFT,
  PUBLISHED,
  ENDED
}
