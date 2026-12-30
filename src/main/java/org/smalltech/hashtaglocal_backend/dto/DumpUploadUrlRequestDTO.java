package org.smalltech.hashtaglocal_backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

/** Ask for an upload link (API design, Part 1): the platform and the file's name. */
@Value
@Builder
@Jacksonized
public class DumpUploadUrlRequestDTO {

  @NotNull(message = "source is required")
  IssueImportSource source;

  @NotBlank(message = "file_name is required")
  String fileName;
}
