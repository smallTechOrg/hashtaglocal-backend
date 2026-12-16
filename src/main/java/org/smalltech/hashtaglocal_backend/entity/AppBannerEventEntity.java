package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;

/**
 * One thing a phone did with a banner: saw it, closed it or tapped its button. Feeds the "Seen /
 * closed" column in Ops. {@code user_id} is empty when the app was signed out.
 */
@Entity
@Table(
    name = "app_banner_events",
    indexes = @Index(name = "idx_app_banner_events_banner", columnList = "banner_id, event"))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AppBannerEventEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "banner_id", nullable = false)
  private Long bannerId;

  @Column(name = "user_id")
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private BannerEventType event;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;
}
