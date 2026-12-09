package org.smalltech.hashtaglocal_backend.repository;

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

  /** The prompts of one type that are in the rotation (the newest version of each). */
  List<QuizPromptEntity> findByTypeAndActiveTrue(QuizPromptType type);
}
