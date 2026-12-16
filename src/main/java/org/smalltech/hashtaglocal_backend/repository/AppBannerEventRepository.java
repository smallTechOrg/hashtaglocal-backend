package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEventEntity;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface AppBannerEventRepository extends JpaRepository<AppBannerEventEntity, Long> {

  /** Event counts per banner, for the Ops list. */
  interface BannerEventCount {
    Long getBannerId();

    BannerEventType getEvent();

    long getTotal();
  }

  @Query(
      "SELECT e.bannerId AS bannerId, e.event AS event, COUNT(e) AS total"
          + " FROM AppBannerEventEntity e GROUP BY e.bannerId, e.event")
  List<BannerEventCount> countByBannerAndEvent();
}
