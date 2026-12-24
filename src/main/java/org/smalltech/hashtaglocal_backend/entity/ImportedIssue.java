package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

/**
 * One issue from an outside platform, as the platform sent it, and the issue of ours it became.
 * (source, source_issue_id) is how the importer knows the record was imported before.
 */
@Entity
@Table(
    name = "imported_issues",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_imported_issues_source_issue",
            columnNames = {"source", "source_issue_id"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ImportedIssue {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 50)
  private IssueImportSource source;

  @Column(name = "source_issue_id", nullable = false, length = 200)
  private String sourceIssueId;

  /** The record exactly as the platform sent it. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private String data;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "issue_id", foreignKey = @ForeignKey(name = "fk_imported_issues_issue"))
  private IssueEntity issue;

  @CreationTimestamp
  @Column(
      name = "created_at",
      nullable = false,
      updatable = false,
      columnDefinition = "timestamp default now()")
  private LocalDateTime createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false, columnDefinition = "timestamp default now()")
  private LocalDateTime updatedAt;
}
