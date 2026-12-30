package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

/** A platform the importer reads, for the Ops importer page. */
@Value
@Builder
public class ImportPlatformDTO {
  String value;
  String label;
  boolean canUpload;

  public static ImportPlatformDTO of(IssueImportSource source) {
    return ImportPlatformDTO.builder()
        .value(source.name())
        .label(source.getLabel())
        .canUpload(source.isCanUpload())
        .build();
  }
}
