package org.smalltech.hashtaglocal_backend.dto;

import java.util.List;
import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;

/** The import's result: one job for each new file, run oldest first, and how they ended. */
@Value
@Builder
public class ImportStartedResponseDTO {
  List<Long> jobIds;
  IssueImportJob.JobStatus status;
}
