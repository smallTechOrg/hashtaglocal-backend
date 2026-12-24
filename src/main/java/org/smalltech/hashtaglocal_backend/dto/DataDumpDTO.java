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
  DataDump.DumpType type;
  String gcsUrl;
  DataDump.Status status;
  Integer objectCount;
  Boolean isActive;
  LocalDateTime createdAt;

  /** The job that imported this dump, when there is one (the dumps list fills it in). */
  Long jobId;

  public static DataDumpDTO of(DataDump dump) {
    return of(dump, null);
  }

  public static DataDumpDTO of(DataDump dump, Long jobId) {
    return DataDumpDTO.builder()
        .dumpId(dump.getId())
        .source(dump.getSource())
        .type(dump.getType())
        .gcsUrl(dump.getGcsUrl())
        .status(dump.getStatus())
        .objectCount(dump.getObjectCount())
        .isActive(dump.getIsActive())
        .createdAt(dump.getCreatedAt())
        .jobId(jobId)
        .build();
  }
}
