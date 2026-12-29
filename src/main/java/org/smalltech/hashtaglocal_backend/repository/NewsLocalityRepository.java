package org.smalltech.hashtaglocal_backend.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface NewsLocalityRepository extends JpaRepository<NewsLocalityEntity, Long> {

  // The parent is needed for the name to search for, also outside a transaction.
  String WITH_LOCALITY =
      "SELECT n FROM NewsLocalityEntity n JOIN FETCH n.locality l LEFT JOIN FETCH l.parent";

  @Query(WITH_LOCALITY + " ORDER BY l.name")
  List<NewsLocalityEntity> findAllByName();

  /**
   * The enabled ones that did not run since {@code before}, or whose last run got nothing done. The
   * one that waits longest comes first.
   */
  @Query(
      WITH_LOCALITY
          + " WHERE n.enabled AND (n.lastRunAt IS NULL OR n.lastRunAt < :before"
          + " OR n.lastStatus = '"
          + NewsLocalityEntity.STATUS_ERROR
          + "') ORDER BY n.lastRunAt NULLS FIRST, n.id")
  List<NewsLocalityEntity> findDue(@Param("before") Instant before);

  @Query(WITH_LOCALITY + " WHERE n.id = :id")
  Optional<NewsLocalityEntity> findWithLocality(@Param("id") Long id);

  @Query(
      "SELECT COUNT(n) > 0 FROM NewsLocalityEntity n WHERE n.enabled"
          + " AND n.locality.hashtag = :hashtag")
  boolean isEnabled(@Param("hashtag") String hashtag);

  /** The app's localities that are not set up for news yet. */
  @Query(
      "SELECT new org.smalltech.hashtaglocal_backend.model.response.NewsAdminData$LocalityOption("
          + "l.id, l.hashtag, l.name) FROM Locality l WHERE NOT EXISTS"
          + " (SELECT n.id FROM NewsLocalityEntity n WHERE n.id = l.id) ORDER BY l.name")
  List<NewsAdminData.LocalityOption> findAvailable();

  /** Stores how a run went; what Ops edited while it was going on stays. */
  @Transactional
  @Modifying
  @Query(
      "UPDATE NewsLocalityEntity n SET n.lastRunAt = :at, n.lastStatus = :status,"
          + " n.lastNote = :note, n.lastNewCount = :added WHERE n.id = :id")
  void recordRun(
      @Param("id") Long id,
      @Param("at") Instant at,
      @Param("status") String status,
      @Param("note") String note,
      @Param("added") int added);
}
