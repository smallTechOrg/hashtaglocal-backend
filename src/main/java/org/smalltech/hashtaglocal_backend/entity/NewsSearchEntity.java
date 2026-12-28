package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;

/** One web search a {@link NewsChannelEntity news channel} runs every day. */
@Entity
@Table(
    name = "news_searches",
    uniqueConstraints =
        @UniqueConstraint(
            name = "news_searches_channel_query_key",
            columnNames = {"channel_id", "query"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NewsSearchEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "channel_id", nullable = false)
  private Long channelId;

  @Column(nullable = false, length = 300)
  private String query;

  /** Only these sites, separated by commas; null = the whole web. */
  @Column(columnDefinition = "text")
  private String sites;

  @Builder.Default
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 10)
  private NewsPeriod period = NewsPeriod.WEEK;

  @Builder.Default
  @Column(nullable = false)
  private boolean enabled = true;

  @Column(name = "last_run_at")
  private Instant lastRunAt;

  @Column(name = "last_result_count")
  private Integer lastResultCount;

  @Column(name = "last_error", columnDefinition = "text")
  private String lastError;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  /** {@link #sites} as a list; empty for the whole web. */
  public List<String> siteList() {
    return sites == null
        ? List.of()
        : Arrays.stream(sites.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
  }
}
