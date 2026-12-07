package org.smalltech.hashtaglocal_backend.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface QuizPromptRepository extends JpaRepository<QuizPromptEntity, Long> {

  /** Every version of one prompt, newest first. */
  List<QuizPromptEntity> findByKeyOrderByVersionDesc(String key);

  Optional<QuizPromptEntity> findFirstByKeyOrderByVersionDesc(String key);

  /** The newest version of every prompt of one type, oldest prompt first. */
  @Query(
      value =
          "SELECT DISTINCT ON (key) * FROM quiz_prompts WHERE type = :type"
              + " ORDER BY key, version DESC",
      nativeQuery = true)
  List<QuizPromptEntity> findLatestOfType(@Param("type") String type);

  /** The version of the evaluation prompt in use. */
  Optional<QuizPromptEntity> findFirstByTypeAndActiveTrueOrderByVersionDesc(QuizPromptType type);

  boolean existsByKey(String key);

  /**
   * The next generator prompt: the active one that wrote the fewest quizzes since {@code since},
   * ties broken at random. Prompts take turns this way without any "used" flag, and a prompt that
   * just wrote a rejected quiz is not picked again for the retry.
   */
  @Query(
      value =
          "SELECT p.* FROM quiz_prompts p"
              + " LEFT JOIN quizzes q ON q.quiz_prompt_id = p.id AND q.created_at > :since"
              + " WHERE p.type = 'GENERATOR' AND p.is_active"
              + " GROUP BY p.id ORDER BY COUNT(q.id), random() LIMIT 1",
      nativeQuery = true)
  Optional<QuizPromptEntity> pickLeastUsedGenerator(@Param("since") LocalDateTime since);
}
