package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface IssueImportStatusRepository extends JpaRepository<IssueImportStatus, Long> {
  List<IssueImportStatus> findByJobId(Long jobId);
}
