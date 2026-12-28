package org.smalltech.hashtaglocal_backend.model.enums;

/** Where a news story stands. Only {@code APPROVED} stories are public. */
public enum NewsStatus {
  /** Waits for Ops. */
  PENDING,
  APPROVED,
  REJECTED,
  /** The filter left it out; Ops can bring it back. */
  DROPPED,
  /** Another page about a story we already have. */
  DUPLICATE,
  /** A newer version of the story took its place. */
  REPLACED
}
