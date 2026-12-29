package org.smalltech.hashtaglocal_backend.entity;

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
import java.time.Instant;
import java.time.LocalDate;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UpdateTimestamp;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;

/**
 * One page the news filter read, or a story Ops added. The headline and summary are our own words;
 * the page's text is never stored. The whole flow is in NEWS_DESIGN.md.
 */
@Entity
@Table(
    name = "news_stories",
    uniqueConstraints =
        @UniqueConstraint(
            name = "news_stories_locality_url_key",
            columnNames = {"locality_id", "url"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NewsStoryEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** The locality whose searches found it; {@link #hashtag} says what it is about. */
  @Column(name = "locality_id", nullable = false)
  private Long localityId;

  @ManyToOne(fetch = FetchType.EAGER, optional = false)
  @JoinColumn(name = "source_id", nullable = false)
  private NewsSourceEntity source;

  /** The page, without tracking parameters ({@code NewsLinks.clean}). */
  @Column(nullable = false, length = 2000)
  private String url;

  /** The page's own title, shown to Ops only. */
  @Column(name = "source_title", length = 500)
  private String sourceTitle;

  @Column(name = "published_on")
  private LocalDate publishedOn;

  /** The hashtag the story is about, with the '#'; empty when the filter could not name it. */
  @Column(nullable = false, length = 100)
  private String hashtag;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private NewsCategory category;

  /** Empty when the filter wrote none; then Ops must, before the story can be public. */
  @Column(nullable = false, length = 160)
  private String headline;

  @Column(nullable = false, length = 500)
  private String summary;

  @Column(length = 200)
  private String place;

  @Column(name = "starts_on")
  private LocalDate startsOn;

  @Column(name = "ends_on")
  private LocalDate endsOn;

  /** The last day the story is public. */
  @Column(name = "show_until", nullable = false)
  private LocalDate showUntil;

  /** Null when Ops added the story. */
  @Enumerated(EnumType.STRING)
  @Column(length = 10)
  private NewsVerdict verdict;

  /** Why the filter decided so. */
  @Column(length = 500)
  private String reason;

  /** Checks that failed, one per line, for Ops. */
  @Column(columnDefinition = "text")
  private String checks;

  /** Short quotes from the page that support the story, one per line, for Ops. */
  @Column(columnDefinition = "text")
  private String proof;

  /** The provider and model that judged the page. */
  @Column(name = "judged_by", length = 100)
  private String judgedBy;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private NewsStatus status;

  @Column(name = "duplicate_of_id")
  private Long duplicateOfId;

  /** The version this one updates; it becomes {@code REPLACED} when this one is approved. */
  @Column(name = "replaces_id")
  private Long replacesId;

  @Column(name = "review_note", length = 500)
  private String reviewNote;

  @Column(name = "reviewed_at")
  private Instant reviewedAt;

  @Column(name = "reviewed_by")
  private Long reviewedBy;

  /** When the story was last searched again for changes. */
  @Column(name = "followed_up_at")
  private Instant followedUpAt;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;
}
