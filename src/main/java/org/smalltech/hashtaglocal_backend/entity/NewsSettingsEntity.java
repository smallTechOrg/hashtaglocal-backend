package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UpdateTimestamp;

/** What is the same for the news of every locality. The table has one row. */
@Entity
@Table(name = "news_settings")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class NewsSettingsEntity {

  public static final Short ONLY_ROW = 1;

  @Id private Short id = ONLY_ROW;

  /** What belongs in the news, in plain words; part of the filter's instructions. */
  @Column(nullable = false, columnDefinition = "text")
  private String brief;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;
}
