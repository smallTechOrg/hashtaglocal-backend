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
import org.smalltech.hashtaglocal_backend.model.BannerKind;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.BannerState;
import org.smalltech.hashtaglocal_backend.model.BannerStatus;

/**
 * A message Ops shows at the top of the mobile app's main tabs, written from the Ops Dashboard
 * (Notification → In-app banners). Created by {@code db/migration/V16__app_banners.sql}.
 *
 * <p>Who sees it: phones on {@link #platform} whose app version is at least {@link #minVersion} and
 * older than {@link #maxVersion} (either may be empty). When: from {@link #startsAt} until {@link
 * #endsAt} (empty = until turned off). When several are live for a phone, the app shows the lowest
 * {@link #displayOrder} first.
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

  /** Text of the optional button, e.g. "Update now". */
  @Column(name = "button_label", length = 30)
  private String buttonLabel;

  /** Where the button goes. Empty on an UPDATE banner = the app's store page. */
  @Column(name = "button_url", length = 500)
  private String buttonUrl;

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

  /** Null on a draft; set to the publish time when Ops publishes without one. */
  @Column(name = "starts_at")
  private Instant startsAt;

  @Column(name = "ends_at")
  private Instant endsAt;

  @Builder.Default
  @Column(name = "display_order", nullable = false)
  private int displayOrder = 0;

  @Builder.Default
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private BannerStatus status = BannerStatus.DRAFT;

  @Column(name = "created_by_admin_id")
  private Long createdByAdminId;

  /** Phones that saw it (the app reports once per phone). Only ever incremented in the database. */
  @Builder.Default
  @Column(name = "seen_count", nullable = false, updatable = false)
  private long seenCount = 0;

  /** Times it was closed. */
  @Builder.Default
  @Column(name = "dismissed_count", nullable = false, updatable = false)
  private long dismissedCount = 0;

  /** Times its button was tapped. */
  @Builder.Default
  @Column(name = "clicked_count", nullable = false, updatable = false)
  private long clickedCount = 0;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  /** DRAFT / SCHEDULED / LIVE / ENDED at {@code now}. */
  public BannerState stateAt(Instant now) {
    return switch (status) {
      case DRAFT -> BannerState.DRAFT;
      case ENDED -> BannerState.ENDED;
      case PUBLISHED -> {
        if (endsAt != null && !now.isBefore(endsAt)) {
          yield BannerState.ENDED;
        }
        if (startsAt != null && now.isBefore(startsAt)) {
          yield BannerState.SCHEDULED;
        }
        yield BannerState.LIVE;
      }
    };
  }
}
