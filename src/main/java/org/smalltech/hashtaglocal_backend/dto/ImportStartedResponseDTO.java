package org.smalltech.hashtaglocal_backend.dto;

import java.util.List;
import lombok.Builder;
import lombok.Value;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;

/** Import has started: one job for each new file, run oldest first. */
@Value
@Builder
public class ImportStartedResponseDTO {
  List<Long> jobIds;
  IssueImportJob.JobStatus status;
}
