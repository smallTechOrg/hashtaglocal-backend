package org.smalltech.hashtaglocal_backend.repository;

import java.time.LocalDateTime;
import org.smalltech.hashtaglocal_backend.entity.FeedModerationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface FeedModerationRepository extends JpaRepository<FeedModerationEntity, Long> {

  /**
   * How many posts got an AI verdict since {@code since} (only an AI verdict records the model).
   * Used for the daily cap on AI moderation calls.
   */
  long countByEvaluatedAtGreaterThanEqualAndAiModelIsNotNull(LocalDateTime since);
}
