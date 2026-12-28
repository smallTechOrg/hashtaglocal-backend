package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

/**
 * Who published a news page: a website or a social media account. Added by itself the first time a
 * page of it is read.
 */
@Entity
@Table(name = "news_sources")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NewsSourceEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** {@code thehindu.com}, or {@code x.com/blrcitytraffic} for a social media account. */
  @Column(name = "source_key", nullable = false, unique = true, length = 255)
  private String key;

  /** The name shown in the app. */
  @Column(nullable = false, length = 200)
  private String name;

  /** The organisation that decides the thing itself, e.g. the traffic police. */
  @Builder.Default
  @Column(nullable = false)
  private boolean official = false;

  /** Off = none of its stories are public. */
  @Builder.Default
  @Column(name = "show_in_app", nullable = false)
  private boolean showInApp = true;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;
}
