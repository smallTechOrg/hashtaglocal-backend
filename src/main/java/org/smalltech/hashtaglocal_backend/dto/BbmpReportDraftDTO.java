package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;

/**
 * The SmartOne BLR (BBMP) complaint form as the AI filled it: the {@code draft} of a {@link
 * PortalReportDraftDTO} whose portal is {@code SMARTONEBLR}.
 */
@Value
@Builder
public class BbmpReportDraftDTO {

  /** The portal category, spelled as in the list. */
  String category;

  /** One of the category's sub-categories, spelled as in the list. */
  String subCategory;

  /** The description as the portal accepts it (letters and spaces only); null when none. */
  String description;
}
