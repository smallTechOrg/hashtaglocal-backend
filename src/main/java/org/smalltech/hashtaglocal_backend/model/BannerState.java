package org.smalltech.hashtaglocal_backend.model;

/**
 * What Ops sees: whether a banner is active, combined with its time window, at the moment of
 * asking.
 */
public enum BannerState {
  /** Not active: the app does not show it. */
  OFF,
  /** Active, but starts_at is still ahead. */
  SCHEDULED,
  /** Active and inside its time window: the app shows it. */
  LIVE,
  /** Active, but past ends_at: the app no longer shows it. */
  ENDED
}
