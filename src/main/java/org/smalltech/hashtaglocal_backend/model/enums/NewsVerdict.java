package org.smalltech.hashtaglocal_backend.model.enums;

/** What the filter thinks of a page. {@code UNSURE} goes to Ops with a note saying why. */
public enum NewsVerdict {
  KEEP,
  DROP,
  UNSURE
}
