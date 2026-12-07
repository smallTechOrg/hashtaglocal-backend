package org.smalltech.hashtaglocal_backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

/**
 * A complaint already filed on a gov portal by hand (outside the Ops report), to store against an
 * issue so it is shown and tracked like the ones Ops files.
 */
@Value
@Builder
@Jacksonized
public class LinkComplaintRequestDTO {

  /** The portal, named as the report call's {@code context.portal} names it: SMARTONEBLR. */
  @NotBlank(message = "portal is required")
  String portal;

  /** The portal's complaint number. */
  @NotBlank(message = "tracking_id is required")
  @Pattern(
      regexp = "\\s*\\d{1,18}\\s*",
      message = "tracking_id must be the portal's complaint number")
  String trackingId;
}
