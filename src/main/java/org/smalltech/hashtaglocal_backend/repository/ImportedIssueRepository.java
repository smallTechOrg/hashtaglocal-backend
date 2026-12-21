package org.smalltech.hashtaglocal_backend.repository;

import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.ImportedIssue;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ImportedIssueRepository extends JpaRepository<ImportedIssue, Long> {

  /** Find whether an issue was already imported. */
  @EntityGraph(attributePaths = {"issue"})
  Optional<ImportedIssue> findBySourceAndSourceIssueId(
      IssueImportSource source, String sourceIssueId);
}
