package org.smalltech.hashtaglocal_backend.repository;

import java.time.Instant;
import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface NewsSearchRepository extends JpaRepository<NewsSearchEntity, Long> {

  List<NewsSearchEntity> findAllByOrderByIdAsc();

  List<NewsSearchEntity> findAllByChannelIdAndEnabledTrueOrderByIdAsc(Long channelId);

  /** Stores how a search went: the number of results, or the error. */
  @Transactional
  @Modifying
  @Query(
      "UPDATE NewsSearchEntity s SET s.lastRunAt = :at, s.lastResultCount = :results,"
          + " s.lastError = :error WHERE s.id = :id")
  void recordRun(
      @Param("id") Long id,
      @Param("at") Instant at,
      @Param("results") Integer results,
      @Param("error") String error);
}
