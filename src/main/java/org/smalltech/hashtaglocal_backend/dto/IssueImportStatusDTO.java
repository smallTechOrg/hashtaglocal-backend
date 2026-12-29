package org.smalltech.hashtaglocal_backend.dto;

import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;

/**
 * What happened to one record in a job: its platform issue ID, the result, and why (the reason a
 * record was skipped or failed, or a note such as "photo not copied"; null when there is none).
 */
@Value
@Builder
public class IssueImportStatusDTO {
  String sourceIssueId;
  IssueImportStatus.ImportStatus importStatus;
  String errorMessage;

  public static IssueImportStatusDTO of(IssueImportStatus status) {
    return IssueImportStatusDTO.builder()
        .sourceIssueId(status.getSourceIssueId())
        .importStatus(status.getImportStatus())
        .errorMessage(status.getErrorMessage())
        .build();
  }
}
