package org.smalltech.hashtaglocal_backend.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface IssueRepository extends JpaRepository<IssueEntity, Long> {
  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  Optional<IssueEntity> findById(Long id);

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  List<IssueEntity> findAll();

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  List<IssueEntity> findByStatus(IssueStatusModel status);

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  @Query(
      "SELECT i FROM IssueEntity i WHERE i.status IN :statuses AND i.createdAt >= :startDate AND (i.source IS NULL OR (i.createdAt >= :importedSince AND EXISTS (SELECT a FROM IssueActionEntity a WHERE a.issueEntity = i AND a.media IS NOT NULL))) ORDER BY i.createdAt DESC")
  List<IssueEntity> findByStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
      @Param("statuses") List<IssueStatusModel> statuses,
      @Param("startDate") LocalDateTime startDate,
      @Param("importedSince") LocalDateTime importedSince);

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  @Query(
      "SELECT i FROM IssueEntity i WHERE i.status IN :statuses AND i.createdAt >= :startDate AND (i.source IS NULL OR (i.createdAt >= :importedSince AND EXISTS (SELECT a FROM IssueActionEntity a WHERE a.issueEntity = i AND a.media IS NOT NULL))) AND LOWER(i.location.locality.hashtag) = LOWER(:localityHashtag) ORDER BY i.createdAt DESC")
  List<IssueEntity> findByStatusInAndCreatedAtAfterAndLocalityHashtagOrderByCreatedAtDesc(
      @Param("statuses") List<IssueStatusModel> statuses,
      @Param("startDate") LocalDateTime startDate,
      @Param("importedSince") LocalDateTime importedSince,
      @Param("localityHashtag") String localityHashtag);

  @Query(
      value =
          "SELECT i.* FROM issues i "
              + "INNER JOIN locations l ON i.location_id = l.id "
              + "WHERE i.status IN :statuses "
              + "AND i.created_at >= :startDate "
              + "AND ST_DWithin(l.point::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography, :radiusMeters) "
              + "ORDER BY i.created_at DESC",
      nativeQuery = true)
  List<IssueEntity> findByStatusInAndCreatedAtAfterAndWithinRadius(
      @Param("statuses") List<String> statuses,
      @Param("startDate") LocalDateTime startDate,
      @Param("lat") double lat,
      @Param("lng") double lng,
      @Param("radiusMeters") double radiusMeters);

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  @Query(
      "SELECT i FROM IssueEntity i WHERE (i.status IN :statuses OR (i.status = org.smalltech.hashtaglocal_backend.model.IssueStatusModel.ONHOLD AND i.userEntity.id = :ownerUserId)) AND i.createdAt >= :startDate AND (i.source IS NULL OR (i.createdAt >= :importedSince AND EXISTS (SELECT a FROM IssueActionEntity a WHERE a.issueEntity = i AND a.media IS NOT NULL))) ORDER BY i.createdAt DESC")
  List<IssueEntity> findByStatusInOrOnholdOwnedAndCreatedAtAfterOrderByCreatedAtDesc(
      @Param("statuses") List<IssueStatusModel> statuses,
      @Param("ownerUserId") Long ownerUserId,
      @Param("startDate") LocalDateTime startDate,
      @Param("importedSince") LocalDateTime importedSince);

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  @Query(
      "SELECT i FROM IssueEntity i WHERE (i.status IN :statuses OR (i.status = org.smalltech.hashtaglocal_backend.model.IssueStatusModel.ONHOLD AND i.userEntity.id = :ownerUserId)) AND i.createdAt >= :startDate AND (i.source IS NULL OR (i.createdAt >= :importedSince AND EXISTS (SELECT a FROM IssueActionEntity a WHERE a.issueEntity = i AND a.media IS NOT NULL))) AND LOWER(i.location.locality.hashtag) = LOWER(:localityHashtag) ORDER BY i.createdAt DESC")
  List<IssueEntity>
      findByStatusInOrOnholdOwnedAndCreatedAtAfterAndLocalityHashtagOrderByCreatedAtDesc(
          @Param("statuses") List<IssueStatusModel> statuses,
          @Param("ownerUserId") Long ownerUserId,
          @Param("startDate") LocalDateTime startDate,
          @Param("importedSince") LocalDateTime importedSince,
          @Param("localityHashtag") String localityHashtag);

  @Query(
      value =
          "SELECT i.* FROM issues i "
              + "INNER JOIN locations l ON i.location_id = l.id "
              + "WHERE (i.status IN :statuses OR (i.status = 'ONHOLD' AND i.user_id = :ownerUserId)) "
              + "AND i.created_at >= :startDate "
              + "AND (i.source IS NULL OR (i.created_at >= :importedSince "
              + "AND EXISTS (SELECT 1 FROM issue_actions a WHERE a.issue_id = i.id AND a.media_id IS NOT NULL))) "
              + "AND ST_DWithin(l.point::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography, :radiusMeters) "
              + "ORDER BY i.created_at DESC",
      nativeQuery = true)
  List<IssueEntity> findByStatusInOrOnholdOwnedAndCreatedAtAfterAndWithinRadius(
      @Param("statuses") List<String> statuses,
      @Param("ownerUserId") Long ownerUserId,
      @Param("startDate") LocalDateTime startDate,
      @Param("importedSince") LocalDateTime importedSince,
      @Param("lat") double lat,
      @Param("lng") double lng,
      @Param("radiusMeters") double radiusMeters);

  @Query(
      "SELECT COUNT(i) FROM IssueEntity i WHERE i.userEntity.id = :userId AND i.status <> org.smalltech.hashtaglocal_backend.model.IssueStatusModel.REJECTED")
  long countByUserExcludingRejected(@Param("userId") Long userId);

  @Query(
      "SELECT COUNT(i) FROM IssueEntity i WHERE i.userEntity.id = :userId AND i.status = :status")
  long countByUserAndStatus(@Param("userId") Long userId, @Param("status") IssueStatusModel status);

  @Query(
      "SELECT COUNT(i) FROM IssueEntity i WHERE i.userEntity.id = :userId AND i.status IN :statuses")
  long countByUserAndStatusIn(
      @Param("userId") Long userId, @Param("statuses") List<IssueStatusModel> statuses);

  // ---- Metrics ----
  // "Issues reported" counts our users' reports only: imported issues (source set) were reported on
  // their platform, and their platform dates would change past weeks' numbers on every import.

  @Query(
      "SELECT COUNT(i) FROM IssueEntity i WHERE i.createdAt BETWEEN :start AND :end"
          + " AND i.source IS NULL"
          + " AND i.status <> org.smalltech.hashtaglocal_backend.model.IssueStatusModel.REJECTED")
  long countReportedBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

  @EntityGraph(attributePaths = {"userEntity", "location", "location.locality"})
  @Query(
      "SELECT i FROM IssueEntity i WHERE i.createdAt BETWEEN :start AND :end"
          + " AND i.source IS NULL"
          + " AND i.status <> org.smalltech.hashtaglocal_backend.model.IssueStatusModel.REJECTED"
          + " ORDER BY i.createdAt DESC")
  List<IssueEntity> findReportedBetween(
      @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
}
