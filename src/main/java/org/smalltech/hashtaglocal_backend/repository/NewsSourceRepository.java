package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface NewsSourceRepository extends JpaRepository<NewsSourceEntity, Long> {

  Optional<NewsSourceEntity> findByKey(String key);

  /** A source and how many stories it has that Ops saw as worth keeping. */
  record SourceUse(NewsSourceEntity source, long storyCount) {}

  @Query(
      "SELECT new org.smalltech.hashtaglocal_backend.repository.NewsSourceRepository$SourceUse(s,"
          + " (SELECT COUNT(n) FROM NewsStoryEntity n WHERE n.source = s AND n.status <>"
          + " org.smalltech.hashtaglocal_backend.model.enums.NewsStatus.DROPPED))"
          + " FROM NewsSourceEntity s ORDER BY LOWER(s.name), s.id")
  List<SourceUse> findAllWithUse();
}
