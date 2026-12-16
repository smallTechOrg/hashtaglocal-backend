package org.smalltech.hashtaglocal_backend.model;

/** What Ops sees: a banner's status combined with its time window, at the moment of asking. */
public enum BannerState {
  DRAFT,
  /** Published, but starts_at is still ahead. */
  SCHEDULED,
  /** Published and inside its time window: the app shows it. */
  LIVE,
  /** Turned off, or past ends_at. */
  ENDED
}
