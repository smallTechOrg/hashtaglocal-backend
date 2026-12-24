package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

@Entity
@Table(name = "issue_import_jobs")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IssueImportJob {

  public enum JobStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 50)
  private IssueImportSource source;

  @Column(nullable = false)
  private LocalDateTime startedAt;

  private LocalDateTime completedAt;

  @Column(name = "total_count", nullable = false)
  @Builder.Default
  private Integer totalCount = 0;

  @Column(nullable = false)
  @Builder.Default
  private Integer successCount = 0;

  @Column(nullable = false)
  @Builder.Default
  private Integer failureCount = 0;

  @Column(nullable = false)
  @Builder.Default
  private Integer skippedCount = 0;

  /** How many already-imported issues this job changed. */
  @Column(nullable = false, columnDefinition = "integer default 0")
  @Builder.Default
  private Integer updatedCount = 0;

  /** The data_dumps rows (files) this job imported. */
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "data_dump_ids", columnDefinition = "bigint[]")
  private List<Long> dataDumpIds;

  /** The version of the platform's mapper this job used (null for jobs from before versions). */
  @Column(name = "mapper_version")
  private Integer mapperVersion;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 50)
  @Builder.Default
  private JobStatus status = JobStatus.RUNNING;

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
