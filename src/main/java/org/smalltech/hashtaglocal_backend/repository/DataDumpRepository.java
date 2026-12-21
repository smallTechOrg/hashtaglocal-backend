package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface DataDumpRepository extends JpaRepository<DataDump, Long> {

  /** See the dumps: a platform's files, newest first. */
  List<DataDump> findBySourceOrderByCreatedAtDesc(IssueImportSource source);

  /** Find all new files for this platform: UPLOADED and active, oldest first. */
  List<DataDump> findBySourceAndStatusAndIsActiveTrueOrderByCreatedAtAsc(
      IssueImportSource source, DataDump.Status status);
}
