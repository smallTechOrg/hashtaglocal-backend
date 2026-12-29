package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A {@link Locality} we collect news for: a country, a region, a city or an area inside one. The
 * {@link NewsSearchEntity searches} and the brief are the same for all. See NEWS_DESIGN.md.
 */
@Entity
@Table(name = "news_localities")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NewsLocalityEntity {

  public static final String STATUS_OK = "ok";

  /** Some searches or pages failed; tomorrow's run tries them again. */
  public static final String STATUS_PARTIAL = "partial";

  /** The search or the AI stopped working; the next call of the same day tries again. */
  public static final String STATUS_ERROR = "error";

  /** The locality's own id. */
  @Id
  @Column(name = "locality_id")
  private Long id;

  @MapsId
  @OneToOne(fetch = FetchType.EAGER, optional = false)
  @JoinColumn(name = "locality_id")
  private Locality locality;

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

  /** With the '#', e.g. {@code #bengaluru}. */
  public String hashtag() {
    return locality.getHashtag();
  }

  /** The name to search for: "Bengaluru", or "Koramangala Bengaluru" for an area inside a city. */
  public String searchName() {
    Locality parent = locality.getParent();
    boolean insideAnother = parent != null && parent.getParent() != null;
    return insideAnother ? locality.getName() + " " + parent.getName() : locality.getName();
  }

  /** For the filter: "Bengaluru in India (#bengaluru)". */
  public String describe() {
    Locality parent = locality.getParent();
    String where = parent == null ? "" : " in " + parent.getName();
    return locality.getName() + where + " (" + hashtag() + ")";
  }
}
