package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.model.PortalEnum;

/**
 * A draft complaint for one issue, for the Ops page to show before the reviewer files it. {@code
 * portal} says which portal the issue goes to, and so how to read {@code draft}: each portal has
 * its own form. SmartOne BLR is the only one today; its draft is a {@link BbmpReportDraftDTO}.
 */
@Value
@Builder
public class PortalReportDraftDTO {

  /** The portal, named as the report call's {@code context.portal} names it. */
  PortalEnum portal;

  /** The portal's form as the AI filled it. */
  BbmpReportDraftDTO draft;
}
