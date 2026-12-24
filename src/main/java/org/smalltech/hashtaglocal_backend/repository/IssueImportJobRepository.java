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

  /** Whether an import for this platform is already running. */
  boolean existsBySourceAndStatus(IssueImportSource source, IssueImportJob.JobStatus status);
}
