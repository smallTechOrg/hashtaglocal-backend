package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface AppBannerRepository extends JpaRepository<AppBannerEntity, Long> {

  List<AppBannerEntity> findAllByOrderByIdDesc();

  List<AppBannerEntity> findAllByStatusOrderByDisplayOrderAscIdAsc(BannerStatus status);

  // Counters are added to in the database, so taps from many phones at once are all counted.
  // Each returns the number of rows changed: 0 = no banner with this id.

  @Modifying
  @Query("UPDATE AppBannerEntity b SET b.seenCount = b.seenCount + 1 WHERE b.id = :id")
  int incrementSeen(@Param("id") Long id);

  @Modifying
  @Query("UPDATE AppBannerEntity b SET b.dismissedCount = b.dismissedCount + 1 WHERE b.id = :id")
  int incrementDismissed(@Param("id") Long id);

  @Modifying
  @Query("UPDATE AppBannerEntity b SET b.clickedCount = b.clickedCount + 1 WHERE b.id = :id")
  int incrementClicked(@Param("id") Long id);
}
