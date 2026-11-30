package org.smalltech.hashtaglocal_backend.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.FeedPostEntity;
import org.smalltech.hashtaglocal_backend.model.FeedPostStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface FeedPostRepository extends JpaRepository<FeedPostEntity, Long> {

  /**
   * First page of the public timeline for a locality, newest first. Ordered by {@code (createdAt,
   * id)} DESC. Caller supplies a {@code Pageable} of size {@code limit}.
   */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE p.locality.id = :localityId "
          + "AND (p.status = :status "
          + "     OR (:viewerUserId IS NOT NULL AND p.author.id = :viewerUserId)) "
          + "AND p.pinned = false "
          + "AND (p.publishedAt IS NULL OR p.publishedAt <= :now) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findTimelineFirstPage(
      @Param("localityId") Long localityId,
      @Param("status") FeedPostStatus status,
      @Param("now") LocalDateTime now,
      @Param("viewerUserId") Long viewerUserId,
      Pageable pageable);

  /**
   * Subsequent timeline page: rows strictly older than the cursor {@code (createdAt, id)}.
   * Tuple-compared so rows sharing a timestamp are never skipped.
   */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE p.locality.id = :localityId "
          + "AND (p.status = :status "
          + "     OR (:viewerUserId IS NOT NULL AND p.author.id = :viewerUserId)) "
          + "AND p.pinned = false "
          + "AND (p.publishedAt IS NULL OR p.publishedAt <= :now) "
          + "AND (p.createdAt < :cursorCreatedAt "
          + "     OR (p.createdAt = :cursorCreatedAt AND p.id < :cursorId)) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findTimelineAfter(
      @Param("localityId") Long localityId,
      @Param("status") FeedPostStatus status,
      @Param("now") LocalDateTime now,
      @Param("viewerUserId") Long viewerUserId,
      @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
      @Param("cursorId") Long cursorId,
      Pageable pageable);

  // -------------------------------------------------------------------------
  // Aggregated timeline for a parent (root) locality: the parent's own posts
  // (e.g. #india admin national posts) PLUS every child locality's posts. Each
  // post keeps its own locality, so the client can show a per-post marker.
  // -------------------------------------------------------------------------

  /** First page of the aggregated timeline for {@code rootId} (self + children). */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE (p.locality.id = :rootId OR p.locality.parent.id = :rootId) "
          + "AND (p.status = :status "
          + "     OR (:viewerUserId IS NOT NULL AND p.author.id = :viewerUserId)) "
          + "AND p.pinned = false "
          + "AND p.kind != org.smalltech.hashtaglocal_backend.model.FeedPostKind.BULLETIN "
          + "AND (p.publishedAt IS NULL OR p.publishedAt <= :now) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findAggregatedTimelineFirstPage(
      @Param("rootId") Long rootId,
      @Param("status") FeedPostStatus status,
      @Param("now") LocalDateTime now,
      @Param("viewerUserId") Long viewerUserId,
      Pageable pageable);

  /** Subsequent aggregated page: older than the cursor. */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE (p.locality.id = :rootId OR p.locality.parent.id = :rootId) "
          + "AND (p.status = :status "
          + "     OR (:viewerUserId IS NOT NULL AND p.author.id = :viewerUserId)) "
          + "AND p.pinned = false "
          + "AND p.kind != org.smalltech.hashtaglocal_backend.model.FeedPostKind.BULLETIN "
          + "AND (p.publishedAt IS NULL OR p.publishedAt <= :now) "
          + "AND (p.createdAt < :cursorCreatedAt "
          + "     OR (p.createdAt = :cursorCreatedAt AND p.id < :cursorId)) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findAggregatedTimelineAfter(
      @Param("rootId") Long rootId,
      @Param("status") FeedPostStatus status,
      @Param("now") LocalDateTime now,
      @Param("viewerUserId") Long viewerUserId,
      @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
      @Param("cursorId") Long cursorId,
      Pageable pageable);

  /** Pinned aggregated posts (self + children) — first page only. */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE (p.locality.id = :rootId OR p.locality.parent.id = :rootId) "
          + "AND p.status = :status "
          + "AND p.pinned = true "
          + "AND (p.publishedAt IS NULL OR p.publishedAt <= :now) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findAggregatedPinned(
      @Param("rootId") Long rootId,
      @Param("status") FeedPostStatus status,
      @Param("now") LocalDateTime now);

  /** Pinned, published posts for a locality (returned on the first page only). */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE p.locality.id = :localityId "
          + "AND p.status = :status "
          + "AND p.pinned = true "
          + "AND (p.publishedAt IS NULL OR p.publishedAt <= :now) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findPinned(
      @Param("localityId") Long localityId,
      @Param("status") FeedPostStatus status,
      @Param("now") LocalDateTime now);

  /**
   * Admin moderation queue: posts in the given statuses (e.g. AI_BLOCKED, FLAGGED), newest first.
   */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE p.status IN :statuses "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findModerationQueueFirstPage(
      @Param("statuses") List<FeedPostStatus> statuses, Pageable pageable);

  /** Admin moderation queue, subsequent page: older than the cursor. */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE p.status IN :statuses "
          + "AND (p.createdAt < :cursorCreatedAt "
          + "     OR (p.createdAt = :cursorCreatedAt AND p.id < :cursorId)) "
          + "ORDER BY p.createdAt DESC, p.id DESC")
  List<FeedPostEntity> findModerationQueueAfter(
      @Param("statuses") List<FeedPostStatus> statuses,
      @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
      @Param("cursorId") Long cursorId,
      Pageable pageable);

  /**
   * Posts stuck awaiting moderation since before {@code cutoff}, oldest first — picked up by the
   * retry sweeper.
   */
  List<FeedPostEntity> findByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
      FeedPostStatus status, LocalDateTime cutoff, Pageable pageable);

  /**
   * The post, with its row locked for the rest of the transaction ({@code SELECT ... FOR UPDATE}),
   * so two moderation workers cannot both apply a verdict.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM FeedPostEntity p WHERE p.id = :id")
  Optional<FeedPostEntity> findByIdForUpdate(@Param("id") Long id);

  /**
   * How many ISSUE_REF posts already exist for an issue, regardless of status. Used by the issue
   * lifecycle listener to avoid duplicating the approval ({@code OPEN}) post.
   */
  @Query(
      "SELECT COUNT(p) FROM FeedPostEntity p "
          + "WHERE p.kind = org.smalltech.hashtaglocal_backend.model.FeedPostKind.ISSUE_REF "
          + "AND p.content.issue.id = :issueId")
  long countIssueRefPosts(@Param("issueId") Long issueId);

  /**
   * Whether a BULLETIN post already exists for a bulletin — the daily job's idempotency check so a
   * re-run never publishes the same bulletin to the feed twice.
   */
  @Query(
      "SELECT COUNT(p) > 0 FROM FeedPostEntity p "
          + "WHERE p.kind = org.smalltech.hashtaglocal_backend.model.FeedPostKind.BULLETIN "
          + "AND p.content.bulletin.id = :bulletinId")
  boolean existsBulletinPost(@Param("bulletinId") Long bulletinId);

  /**
   * Loads a post with everything its push notification needs, in one query. The notification
   * listener runs outside a transaction, so nothing can be loaded later.
   */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "JOIN FETCH p.locality "
          + "LEFT JOIN FETCH p.author "
          + "LEFT JOIN FETCH p.content c "
          + "LEFT JOIN FETCH c.issue i "
          + "LEFT JOIN FETCH i.userEntity "
          + "LEFT JOIN FETCH c.event "
          + "LEFT JOIN FETCH c.media "
          + "LEFT JOIN FETCH c.bulletin "
          + "WHERE p.id = :id")
  Optional<FeedPostEntity> findByIdForNotification(@Param("id") Long id);

  /** The BULLETIN post for a bulletin, if any — used to sync edited summaries into the feed. */
  @Query(
      "SELECT p FROM FeedPostEntity p "
          + "WHERE p.kind = org.smalltech.hashtaglocal_backend.model.FeedPostKind.BULLETIN "
          + "AND p.content.bulletin.id = :bulletinId")
  List<FeedPostEntity> findBulletinPosts(@Param("bulletinId") Long bulletinId);

  /** Count of posts awaiting human moderation (AI blocked or flagged). */
  @Query(
      "SELECT COUNT(p) FROM FeedPostEntity p "
          + "WHERE p.status IN ("
          + "  org.smalltech.hashtaglocal_backend.model.FeedPostStatus.AI_BLOCKED,"
          + "  org.smalltech.hashtaglocal_backend.model.FeedPostStatus.FLAGGED)")
  long countModerationQueue();

  /**
   * Hide every ISSUE_REF post for an issue (set to {@code ADMIN_HIDDEN}) when the issue leaves the
   * publicly-visible OPEN/RESOLVED states (rejected or put back on hold). The public timeline shows
   * {@code PUBLISHED} only, so hidden posts drop out immediately.
   */
  @org.springframework.data.jpa.repository.Modifying
  @Query(
      "UPDATE FeedPostEntity p SET p.status = org.smalltech.hashtaglocal_backend.model.FeedPostStatus.ADMIN_HIDDEN "
          + "WHERE p.kind = org.smalltech.hashtaglocal_backend.model.FeedPostKind.ISSUE_REF "
          + "AND p.status <> org.smalltech.hashtaglocal_backend.model.FeedPostStatus.ADMIN_HIDDEN "
          + "AND p.id IN ("
          + "  SELECT c.post.id FROM FeedPostContentEntity c WHERE c.issue.id = :issueId)")
  int hideIssueRefPosts(@Param("issueId") Long issueId);
}
