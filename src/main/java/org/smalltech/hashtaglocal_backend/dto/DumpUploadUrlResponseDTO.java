package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;

/** The upload link (a signed GCS PUT, 15 minutes) and where the file will be kept. */
@Value
@Builder
public class DumpUploadUrlResponseDTO {
  Long dumpId;
  String uploadUrl;
  String gcsUrl;
}
