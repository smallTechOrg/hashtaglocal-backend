package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface IssueImportJobRepository extends JpaRepository<IssueImportJob, Long> {

  /** Find all import jobs for a platform, newest first. */
  List<IssueImportJob> findBySourceOrderByStartedAtDesc(IssueImportSource source);

  /** The jobs of a platform with this status (RUNNING: the import in progress, if any). */
  List<IssueImportJob> findBySourceAndStatus(
      IssueImportSource source, IssueImportJob.JobStatus status);
}
