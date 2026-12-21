package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;

/** What happened to one record in a job: its platform issue ID and the result. */
@Value
@Builder
public class IssueImportStatusDTO {
  String sourceIssueId;
  IssueImportStatus.ImportStatus importStatus;

  public static IssueImportStatusDTO of(IssueImportStatus status) {
    return IssueImportStatusDTO.builder()
        .sourceIssueId(status.getSourceIssueId())
        .importStatus(status.getImportStatus())
        .build();
  }
}
