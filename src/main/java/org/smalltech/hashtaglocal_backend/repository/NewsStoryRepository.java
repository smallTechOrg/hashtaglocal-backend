package org.smalltech.hashtaglocal_backend.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface NewsStoryRepository extends JpaRepository<NewsStoryEntity, Long> {

  String NO_UPDATE_WAITS =
      "NOT EXISTS (SELECT u.id FROM NewsStoryEntity u WHERE u.replacesId = s.id"
          + " AND u.showUntil >= :today"
          + " AND u.status = org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.PENDING)";

  boolean existsByLocalityIdAndUrl(Long localityId, String url);

  boolean existsByLocalityIdAndUrlAndStatusAndChecks(
      Long localityId, String url, NewsStatus status, String checks);

  /** Whether any run or Ops put this page under one of these hashtags; what was dropped is not. */
  boolean existsByUrlAndHashtagInAndStatusNot(
      String url, Collection<String> hashtags, NewsStatus status);

  @Modifying
  @Query(
      "DELETE FROM NewsStoryEntity s WHERE s.localityId = :localityId AND s.url = :url"
          + " AND s.status = :status AND s.checks = :checks")
  void deletePage(
      @Param("localityId") Long localityId,
      @Param("url") String url,
      @Param("status") NewsStatus status,
      @Param("checks") String checks);

  Page<NewsStoryEntity> findAllByStatus(NewsStatus status, Pageable pageable);

  /**
   * What Ops should look at: stories that have not expired. One with an update waiting is left out,
   * because Ops sees it next to the update; it is back when the update is rejected.
   */
  @Query(
      "SELECT s FROM NewsStoryEntity s"
          + " WHERE s.status = org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.PENDING"
          + " AND s.showUntil >= :today AND "
          + NO_UPDATE_WAITS)
  Page<NewsStoryEntity> findWaiting(@Param("today") LocalDate today, Pageable pageable);

  List<NewsStoryEntity> findAllByDuplicateOfIdInOrderByIdAsc(Collection<Long> storyIds);

  List<NewsStoryEntity> findAllByReplacesIdIn(Collection<Long> storyIds);

  /** The public stories, newest first. */
  @Query(
      "SELECT s FROM NewsStoryEntity s WHERE s.status = org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.APPROVED"
          + " AND s.showUntil >= :today AND (:hashtag IS NULL OR s.hashtag = :hashtag)"
          + " ORDER BY s.createdAt DESC, s.id DESC")
  List<NewsStoryEntity> findPublic(
      @Param("hashtag") String hashtag, @Param("today") LocalDate today);

  /**
   * The stories a new page may be about: waiting, public or rejected ones that have not expired. A
   * story with an update waiting for review is left out, so the next page is compared with the
   * update.
   */
  @Query(
      "SELECT s FROM NewsStoryEntity s"
          + " WHERE s.hashtag IN :hashtags AND s.showUntil >= :today"
          + " AND s.status IN (org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.PENDING,"
          + " org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.APPROVED, org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.REJECTED)"
          + " AND "
          + NO_UPDATE_WAITS
          + " ORDER BY s.id")
  List<NewsStoryEntity> findCurrent(
      @Param("hashtags") Collection<String> hashtags, @Param("today") LocalDate today);

  /**
   * Where Ops disagreed with the filter, for any locality, latest first. A rejection counts only
   * when it says why: without a reason the filter takes the whole topic for unwanted, also when the
   * story was rejected as a duplicate, and drops what matters.
   */
  @Query(
      "SELECT s FROM NewsStoryEntity s WHERE ("
          + "(s.status = org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.REJECTED"
          + " AND s.reviewNote IS NOT NULL"
          + " AND s.verdict <> org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict.DROP)"
          + " OR (s.status = org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.APPROVED"
          + " AND s.verdict = org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict.DROP))"
          + " ORDER BY s.reviewedAt DESC")
  List<NewsStoryEntity> findCorrections(Limit limit);

  /**
   * Public stories that go on after today and were not checked for changes since {@code before}.
   */
  @Query(
      "SELECT s FROM NewsStoryEntity s WHERE s.hashtag IN :hashtags"
          + " AND s.status = org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.APPROVED AND s.showUntil > :today"
          + " AND COALESCE(s.followedUpAt, s.createdAt) < :before"
          + " ORDER BY COALESCE(s.followedUpAt, s.createdAt)")
  List<NewsStoryEntity> findDueForFollowUp(
      @Param("hashtags") Collection<String> hashtags,
      @Param("today") LocalDate today,
      @Param("before") Instant before,
      Limit limit);

  @Transactional
  @Modifying
  @Query("UPDATE NewsStoryEntity s SET s.followedUpAt = :at WHERE s.id = :id")
  void markFollowedUp(@Param("id") Long id, @Param("at") Instant at);
}
