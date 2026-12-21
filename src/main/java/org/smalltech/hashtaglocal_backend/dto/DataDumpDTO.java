package org.smalltech.hashtaglocal_backend.dto;

import java.time.LocalDateTime;
import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

/** One dump (file), as the dumps list and "mark the upload as done" return it. */
@Value
@Builder
public class DataDumpDTO {
  Long dumpId;
  IssueImportSource source;
  DataDump.Status status;
  Integer objectCount;
  Boolean isActive;
  LocalDateTime createdAt;

  public static DataDumpDTO of(DataDump dump) {
    return DataDumpDTO.builder()
        .dumpId(dump.getId())
        .source(dump.getSource())
        .status(dump.getStatus())
        .objectCount(dump.getObjectCount())
        .isActive(dump.getIsActive())
        .createdAt(dump.getCreatedAt())
        .build();
  }
}
