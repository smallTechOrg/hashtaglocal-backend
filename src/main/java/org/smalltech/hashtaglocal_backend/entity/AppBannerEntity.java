package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.smalltech.hashtaglocal_backend.model.enums.BannerKind;
import org.smalltech.hashtaglocal_backend.model.enums.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.enums.BannerState;

/**
 * A message Ops shows at the top of the mobile app's main tabs, written from the Ops Dashboard
 * (Notification → In-app banners). Created by {@code db/migration/V16__app_banners.sql}.
 *
 * <p>Who sees it: phones on {@link #platform} whose app version is at least {@link #minVersion} and
 * older than {@link #maxVersion} (either may be empty). When: from {@link #startsAt} until {@link
 * #endsAt} (empty = until turned off). Only the one banner with {@link #active} true is ever shown;
 * a unique index in the database allows no second one.
 */
@Entity
@Table(name = "app_banners")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AppBannerEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private BannerKind kind;

  @Column(nullable = false, length = 80)
  private String title;

  @Column(nullable = false, length = 300)
  private String message;

  /** True = the banner shows an Update button, which opens the app's store page. */
  @Builder.Default
  @Column(name = "show_update_button", nullable = false)
  private boolean showUpdateButton = false;

  /** Text of the Update button (empty = "Update now"). Empty when the button is off. */
  @Column(name = "button_label", length = 30)
  private String buttonLabel;

  /** False = no close button; the banner stays until Ops turns it off. */
  @Builder.Default
  @Column(nullable = false)
  private boolean dismissible = true;

  /** Lowest app version that sees it (inclusive), or null. */
  @Column(name = "min_version", length = 50)
  private String minVersion;

  /** Versions older than this see it (exclusive), or null. */
  @Column(name = "max_version", length = 50)
  private String maxVersion;

  @Builder.Default
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private BannerPlatform platform = BannerPlatform.ALL;

  /** Empty = from the moment it is turned on (set to that time). */
  @Column(name = "starts_at")
  private Instant startsAt;

  @Column(name = "ends_at")
  private Instant endsAt;

  /** The one banner the app shows. Turning one on turns the others off. */
  @Builder.Default
  @Column(name = "is_active", nullable = false)
  private boolean active = false;

  /**
   * Waiting for its starts_at while another banner stays active. At that time it takes over (turns
   * active, this goes false). At most one banner waits at a time.
   */
  @Builder.Default
  @Column(name = "is_scheduled", nullable = false)
  private boolean scheduled = false;

  @Column(name = "created_by")
  private Long createdBy;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  /** OFF / SCHEDULED / LIVE / ENDED at {@code now}. */
  public BannerState stateAt(Instant now) {
    if (scheduled) {
      return BannerState.SCHEDULED;
    }
    if (!active) {
      return BannerState.OFF;
    }
    if (endsAt != null && !now.isBefore(endsAt)) {
      return BannerState.ENDED;
    }
    if (startsAt != null && now.isBefore(startsAt)) {
      return BannerState.SCHEDULED;
    }
    return BannerState.LIVE;
  }
}
