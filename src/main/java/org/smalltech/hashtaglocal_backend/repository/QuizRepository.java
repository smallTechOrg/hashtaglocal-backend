package org.smalltech.hashtaglocal_backend.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface QuizRepository extends JpaRepository<QuizEntity, Long> {

  /** Quizzes for a locality created since {@code since}; used for the no-repeat window. */
  List<QuizEntity> findByLocality_IdAndCreatedAtAfter(Long localityId, LocalDateTime since);

  /** Quizzes of one state for a locality created since {@code since}. */
  List<QuizEntity> findByLocality_IdAndStatusAndCreatedAtAfter(
      Long localityId, QuizStatus status, LocalDateTime since);

  /** Quizzes in a review state, oldest first within each hashtag. */
  List<QuizEntity> findByStatusOrderByLocality_HashtagAscCreatedAtAsc(QuizStatus status);

  List<QuizEntity> findByStatus(QuizStatus status);

  /**
   * The prompt key of a locality's latest quizzes, newest first, as many as the page size. Rejected
   * quizzes count, and hand-entered ones show as null.
   */
  @Query(
      "SELECT p.key FROM QuizEntity q LEFT JOIN q.quizPrompt p WHERE q.locality.id = :localityId"
          + " ORDER BY q.id DESC")
  List<String> recentPromptKeys(@Param("localityId") Long localityId, Pageable page);

  /**
   * Results of every prompt that wrote at least one quiz, all its versions together; rows are
   * {quiz_prompt_key, generated, llm_rejected, admin_approved, admin_rejected, pending}. A quiz the
   * evaluator rejected is saved as REJECTED with no reviewer, which is how it is told apart from an
   * admin rejection.
   */
  @Query(
      value =
          "SELECT p.key, COUNT(*),"
              + " COUNT(*) FILTER (WHERE q.status = 'REJECTED' AND q.reviewed_by IS NULL),"
              + " COUNT(*) FILTER (WHERE q.status IN ('QUEUED', 'PUBLISHED')"
              + "                  AND q.reviewed_by IS NOT NULL),"
              + " COUNT(*) FILTER (WHERE q.status = 'REJECTED' AND q.reviewed_by IS NOT NULL),"
              + " COUNT(*) FILTER (WHERE q.status = 'PENDING')"
              + " FROM quizzes q JOIN quiz_prompts p ON p.id = q.quiz_prompt_id"
              + " GROUP BY p.key",
      nativeQuery = true)
  List<Object[]> promptResults();

  /** Why one prompt's quizzes were rejected; rows are {rejected_by, reason, count}. */
  @Query(
      value =
          "SELECT CASE WHEN q.reviewed_by IS NULL THEN 'LLM' ELSE 'ADMIN' END, q.rejection_reason,"
              + " COUNT(*) FROM quizzes q JOIN quiz_prompts p ON p.id = q.quiz_prompt_id"
              + " WHERE p.key = :key AND q.status = 'REJECTED'"
              + " GROUP BY 1, 2 ORDER BY 1, 3 DESC",
      nativeQuery = true)
  List<Object[]> rejectionReasonsForPrompt(@Param("key") String key);

  /** Each locality id with its number of quizzes in {@code status}; rows are {id, count}. */
  @Query(
      "SELECT q.locality.id, COUNT(q) FROM QuizEntity q WHERE q.status = :status GROUP BY q.locality.id")
  List<Object[]> countByLocalityForStatus(@Param("status") QuizStatus status);

  /**
   * One random QUEUED quiz for the locality, row-locked so two concurrent runs cannot pick the same
   * quiz. Must run inside a transaction.
   */
  @Query(
      value =
          "SELECT * FROM quizzes WHERE locality_id = :localityId AND status = 'QUEUED'"
              + " ORDER BY random() LIMIT 1 FOR UPDATE SKIP LOCKED",
      nativeQuery = true)
  Optional<QuizEntity> lockRandomQueuedQuiz(@Param("localityId") Long localityId);
}
