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
   * The enabled ones that did not run since {@code before}, or whose last run stopped working
   * before {@code retryBefore}. The one that waits longest comes first.
   */
  @Query(
      WITH_LOCALITY
          + " WHERE n.enabled AND (n.lastRunAt IS NULL OR n.lastRunAt < :before"
          + " OR (n.lastRunAt < :retryBefore AND n.lastStatus = '"
          + NewsLocalityEntity.STATUS_ERROR
          + "')) ORDER BY n.lastRunAt NULLS FIRST, n.id")
  List<NewsLocalityEntity> findDue(
      @Param("before") Instant before, @Param("retryBefore") Instant retryBefore);

  @Query(WITH_LOCALITY + " WHERE n.id = :id")
  Optional<NewsLocalityEntity> findWithLocality(@Param("id") Long id);

  /**
   * A locality of the app, whether or not it was ever set up for news.
   *
   * @param parentId null for a country
   * @param hasNews whether its news is on
   */
  record Node(Long id, String hashtag, String name, Long parentId, boolean hasNews) {}

  @Query(
      "SELECT new org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository$Node("
          + "l.id, l.hashtag, l.name, p.id, COALESCE(n.enabled, false)) FROM Locality l"
          + " LEFT JOIN l.parent p LEFT JOIN NewsLocalityEntity n ON n.id = l.id")
  List<Node> findNodes();

  /** The app's localities that are not set up for news yet. */
  @Query(
      "SELECT new org.smalltech.hashtaglocal_backend.model.response.NewsAdminData$LocalityOption("
          + "l.id, l.hashtag, l.name) FROM Locality l WHERE NOT EXISTS"
          + " (SELECT n.id FROM NewsLocalityEntity n WHERE n.id = l.id) ORDER BY l.name")
  List<NewsAdminData.LocalityOption> findAvailable();

  /** Stores how a run went; what Ops edited while it was going on stays. */
  @Transactional
  @Modifying(clearAutomatically = true)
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
