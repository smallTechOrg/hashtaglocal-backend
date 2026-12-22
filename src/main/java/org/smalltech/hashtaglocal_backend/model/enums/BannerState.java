package org.smalltech.hashtaglocal_backend.model.enums;

/**
 * What Ops sees: whether a banner is active, combined with its time window, at the moment of
 * asking.
 */
public enum BannerState {
  /** Not active: the app does not show it. */
  OFF,
  /** Waiting for starts_at; the active banner, if any, keeps showing until then. */
  SCHEDULED,
  /** Active and inside its time window: the app shows it. */
  LIVE,
  /** Active, but past ends_at: the app no longer shows it. */
  ENDED
}
