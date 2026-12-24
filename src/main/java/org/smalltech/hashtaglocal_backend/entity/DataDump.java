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

/** One file of platform data kept in GCS: a TYG upload or a daily BBMP scrape. */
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

  public enum Status {
    UPLOADING,
    UPLOADED,
    IMPORT_FAILED,
    IMPORTED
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

  @Column(name = "is_active", nullable = false, columnDefinition = "boolean default true")
  @Builder.Default
  private Boolean isActive = true;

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
