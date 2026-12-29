package org.smalltech.hashtaglocal_backend.entity;

import com.vladmihalcea.hibernate.type.json.JsonType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UpdateTimestamp;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;

/**
 * Where a city's civic body takes complaints: a WhatsApp number, an X handle or an email. The issue
 * page offers the channels of the issue's city. Edited on the Ops Dashboard. Created by {@code
 * db/migration/V18__complaint_channels.sql}.
 */
@Entity
// Same name as the unique index V18 creates: where Flyway made it, Hibernate finds it by name and
// leaves it; where Flyway is off (local runs, tests), Hibernate creates it.
@Table(
    name = "complaint_channels",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_complaint_channels_locality_platform_address",
            columnNames = {"locality_id", "platform", "address"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ComplaintChannelEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** The city it covers. */
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "locality_id", nullable = false)
  private Locality locality;

  /** The civic body as people know it, e.g. "PMC". */
  @Column(nullable = false, length = 80)
  private String authority;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private ComplaintPlatform platform;

  /**
   * WhatsApp: digits with the country code (919689900002). X: the handle without '@'. Email: the
   * address.
   */
  @Column(nullable = false)
  private String address;

  /** Issue types it takes (WASTE, POTHOLE, ...); null = every type. */
  @Type(JsonType.class)
  @Column(name = "issue_types", columnDefinition = "jsonb")
  private List<String> issueTypes;

  /** false: switched off, and the app doesn't offer it. Rows are never deleted (soft delete). */
  @Builder.Default
  @Column(name = "is_active", nullable = false)
  private boolean active = true;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  /** True when it takes every issue type. */
  public boolean takesEveryType() {
    return issueTypes == null || issueTypes.isEmpty();
  }

  /** True when it lists this type explicitly. */
  public boolean listsType(String type) {
    return type != null && issueTypes != null && issueTypes.contains(type);
  }
}
