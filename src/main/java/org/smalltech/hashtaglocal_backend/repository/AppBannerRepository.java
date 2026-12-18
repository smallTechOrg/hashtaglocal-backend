package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface AppBannerRepository extends JpaRepository<AppBannerEntity, Long> {

  List<AppBannerEntity> findAllByOrderByIdDesc();

  /** The one active banner, if any. */
  Optional<AppBannerEntity> findFirstByActiveTrue();

  /** The banner waiting for its start time, if any. */
  Optional<AppBannerEntity> findFirstByScheduledTrue();

  /**
   * Cancels the waiting banner unless it is {@code keepId}. Flushed and run before the new one is
   * saved as waiting, so the one-scheduled unique index never sees two.
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "UPDATE AppBannerEntity b SET b.scheduled = false WHERE b.scheduled = true AND b.id <> :keepId")
  int unscheduleAllExcept(@Param("keepId") Long keepId);

  /**
   * Turns off every active banner except {@code keepId}. Flushed and run before the new one is
   * saved active, so the one-active unique index never sees two.
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("UPDATE AppBannerEntity b SET b.active = false WHERE b.active = true AND b.id <> :keepId")
  int deactivateAllExcept(@Param("keepId") Long keepId);
}
