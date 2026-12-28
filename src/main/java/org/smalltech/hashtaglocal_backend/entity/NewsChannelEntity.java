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
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A hashtag we collect news for. Its {@link NewsSearchEntity searches} run once a day and its brief
 * tells the filter what belongs. See NEWS_DESIGN.md.
 */
@Entity
@Table(name = "news_channels")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NewsChannelEntity {

  public static final String STATUS_OK = "ok";

  /** Some searches or pages failed; the next run tries them again. */
  public static final String STATUS_PARTIAL = "partial";

  public static final String STATUS_ERROR = "error";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** With the '#', lower case, e.g. {@code #bengaluru}. */
  @Column(nullable = false, unique = true, length = 100)
  private String hashtag;

  /** ISO country code sent with every search. */
  @Builder.Default
  @Column(nullable = false, length = 2)
  private String country = "IN";

  /** What belongs in this channel, in plain words; part of the filter's instructions. */
  @Column(nullable = false, columnDefinition = "text")
  private String brief;

  @Builder.Default
  @Column(nullable = false)
  private boolean enabled = true;

  @Column(name = "last_run_at")
  private Instant lastRunAt;

  /** {@code ok}, {@code partial}, {@code error}, or null before the first run. */
  @Column(name = "last_status", length = 20)
  private String lastStatus;

  @Column(name = "last_note", columnDefinition = "text")
  private String lastNote;

  /** Stories the last run added for Ops to review. */
  @Column(name = "last_new_count")
  private Integer lastNewCount;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;
}
