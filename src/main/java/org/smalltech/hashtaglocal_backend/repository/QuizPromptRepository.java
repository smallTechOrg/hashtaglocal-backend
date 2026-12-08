package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface QuizPromptRepository extends JpaRepository<QuizPromptEntity, Long> {

  /** Every version of one prompt, newest first. */
  List<QuizPromptEntity> findByKeyOrderByVersionDesc(String key);

  Optional<QuizPromptEntity> findFirstByKeyOrderByVersionDesc(String key);

  /** The newest version of every prompt of one type that has not been deleted. */
  @Query(
      value =
          "SELECT DISTINCT ON (key) * FROM quiz_prompts WHERE type = :type AND deleted_at IS NULL"
              + " ORDER BY key, version DESC",
      nativeQuery = true)
  List<QuizPromptEntity> findLatestOfType(@Param("type") String type);

  /** The version of the evaluation prompt in use. */
  Optional<QuizPromptEntity> findFirstByTypeAndActiveTrueOrderByVersionDesc(QuizPromptType type);

  boolean existsByKey(String key);

  /**
   * The generator prompts in the rotation, locked until the transaction ends so that two
   * generations running together cannot take the same turn. NO KEY UPDATE, not UPDATE: saving a
   * quiz holds a key-share lock on its prompt row, which this must not wait for.
   */
  @Query(
      value =
          "SELECT * FROM quiz_prompts WHERE type = 'GENERATOR' AND is_active"
              + " AND deleted_at IS NULL ORDER BY id FOR NO KEY UPDATE",
      nativeQuery = true)
  List<QuizPromptEntity> lockActiveGenerators();

  /** Counts a reply that could not be read as a quiz. */
  @Modifying
  @Query(
      "UPDATE QuizPromptEntity p SET p.unreadableReplies = p.unreadableReplies + 1,"
          + " p.unreadableInARow = p.unreadableInARow + 1 WHERE p.id = :id")
  void countUnreadableReply(@Param("id") Long id);

  /** A readable reply ends the run of unreadable ones. */
  @Modifying
  @Query(
      "UPDATE QuizPromptEntity p SET p.unreadableInARow = 0"
          + " WHERE p.id = :id AND p.unreadableInARow > 0")
  void resetUnreadableInARow(@Param("id") Long id);

  /**
   * Takes the prompt out of the rotation if it has had {@code limit} unreadable replies in a row.
   * Returns 1 when it did.
   */
  @Modifying
  @Query(
      "UPDATE QuizPromptEntity p SET p.active = false, p.autoRemoved = true"
          + " WHERE p.id = :id AND p.active = true AND p.unreadableInARow >= :limit")
  int removeIfUnreadable(@Param("id") Long id, @Param("limit") int limit);

  /**
   * Deletes every version of a prompt: switched off and marked, not removed, since quizzes point at
   * its rows. A bulk update, so it cannot be undone by a save of a copy read earlier.
   */
  @Modifying
  @Query(
      "UPDATE QuizPromptEntity p SET p.active = false, p.deletedAt = CURRENT_TIMESTAMP,"
          + " p.updatedAt = CURRENT_TIMESTAMP WHERE p.key = :key")
  int markDeleted(@Param("key") String key);

  /** A bulk update, so taking a turn does not count as editing the prompt (updated_at). */
  @Modifying
  @Query("UPDATE QuizPromptEntity p SET p.usedInCycle = :used WHERE p.id IN :ids")
  void setUsedInCycle(@Param("ids") List<Long> ids, @Param("used") boolean used);
}
