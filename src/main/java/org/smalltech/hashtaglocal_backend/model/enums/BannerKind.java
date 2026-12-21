package org.smalltech.hashtaglocal_backend.model.enums;

/** What an in-app banner is about; the app picks its colour and icon from this. */
public enum BannerKind {
  /** A new app version is out (blue). */
  UPDATE,
  /** News, such as a feature coming soon (green). */
  INFO,
  /** Something planned, such as maintenance tonight (amber). */
  WARNING,
  /** Something wrong now, such as server trouble (red). */
  ALERT
}
