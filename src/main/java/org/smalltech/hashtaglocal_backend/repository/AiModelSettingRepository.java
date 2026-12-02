package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.AiModelSettingEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AiModelSettingRepository extends JpaRepository<AiModelSettingEntity, Long> {

  /** The current setting: the newest row. */
  Optional<AiModelSettingEntity> findFirstByOrderByIdDesc();

  /** The latest changes, newest first, for the audit list. */
  List<AiModelSettingEntity> findTop10ByOrderByIdDesc();
}
