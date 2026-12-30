package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

/** One file of platform data kept in GCS: a TYG upload. */
@Entity
@Table(name = "data_dumps")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DataDump {

  public enum DumpType {
    DELTA,
    FULL
  }

  public enum ObjectType {
    ISSUE
  }

  /**
   * INACTIVE: not to be imported. A new dump is INACTIVE until its upload is marked done, then it
   * is UPLOADED (a new file), and IMPORTED or IMPORT_FAILED after its import job.
   */
  public enum Status {
    UPLOADED,
    IMPORT_FAILED,
    IMPORTED,
    INACTIVE
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Enumerated(EnumType.STRING)
  @Column(length = 20)
  private DumpType type;

  @Enumerated(EnumType.STRING)
  @Column(name = "object_type", nullable = false, length = 20)
  private ObjectType objectType;

  @Column(name = "gcs_url", nullable = false, length = 500)
  private String gcsUrl;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private Status status;

  private Integer objectCount;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 50)
  private IssueImportSource source;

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
