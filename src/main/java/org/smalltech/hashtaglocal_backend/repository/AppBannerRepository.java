package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AppBannerRepository extends JpaRepository<AppBannerEntity, Long> {

  List<AppBannerEntity> findAllByOrderByIdDesc();

  List<AppBannerEntity> findAllByStatusOrderByDisplayOrderAscIdAsc(BannerStatus status);
}
