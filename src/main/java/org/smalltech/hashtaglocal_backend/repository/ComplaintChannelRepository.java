package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.ComplaintChannelEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface ComplaintChannelRepository extends JpaRepository<ComplaintChannelEntity, Long> {

  /** Every channel with its city, for the Ops list. */
  @Query(
      "SELECT c FROM ComplaintChannelEntity c JOIN FETCH c.locality l"
          + " ORDER BY l.name, c.platform, c.id")
  List<ComplaintChannelEntity> findAllWithLocality();

  /** The channels the app may offer. The table is small (one or a few rows per city). */
  @Query("SELECT c FROM ComplaintChannelEntity c JOIN FETCH c.locality WHERE c.active = true")
  List<ComplaintChannelEntity> findAllActiveWithLocality();
}
