package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

/**
 * One change of the router0 model, made from the Ops Dashboard (AI provider). Rows are only ever
 * added, so the table doubles as the audit log. The newest row is the current setting; a null
 * {@code model} means "use the {@code ROUTER0_MODEL} env var".
 *
 * <p>Created by {@code db/migration/V6__ai_model_settings.sql}.
 */
@Entity
@Table(name = "ai_model_settings")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiModelSettingEntity {

  public static final int MAX_MODEL = 200;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** The router0 model id; null when reverted to the {@code ROUTER0_MODEL} env var. */
  @Column(length = MAX_MODEL)
  private String model;

  /** The model in use just before this change, for the audit trail. */
  @Column(name = "previous_model", length = MAX_MODEL)
  private String previousModel;

  /** The admin's user id. */
  @Column(name = "changed_by", nullable = false)
  private Long changedBy;

  @CreationTimestamp
  @Column(name = "changed_at", nullable = false, updatable = false)
  private LocalDateTime changedAt;
}
