package org.smalltech.hashtaglocal_backend.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface NewsChannelRepository extends JpaRepository<NewsChannelEntity, Long> {

  List<NewsChannelEntity> findAllByOrderByIdAsc();

  /** The enabled channels; the one that waits longest for a run comes first. */
  @Query("SELECT c FROM NewsChannelEntity c WHERE c.enabled ORDER BY c.lastRunAt NULLS FIRST, c.id")
  List<NewsChannelEntity> findNextToRun();

  Optional<NewsChannelEntity> findByHashtag(String hashtag);

  /** Stores how a run went; what Ops edited while it was going on stays. */
  @Transactional
  @Modifying
  @Query(
      "UPDATE NewsChannelEntity c SET c.lastRunAt = :at, c.lastStatus = :status,"
          + " c.lastNote = :note, c.lastNewCount = :added WHERE c.id = :id")
  void recordRun(
      @Param("id") Long id,
      @Param("at") Instant at,
      @Param("status") String status,
      @Param("note") String note,
      @Param("added") int added);
}
