package org.smalltech.hashtaglocal_backend.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<UserEntity, Long> {
  Optional<UserEntity> findByUsername(String username);

  /**
   * The user row, locked until the transaction ends. Used where a once-per-day karma check must not
   * race against a parallel request for the same user.
   */
  /**
   * Add to (or subtract from) a user's karma in one atomic statement. The only way karma changes:
   * the entity's karma columns are not updatable, so a whole-row save can't overwrite them.
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          "UPDATE users SET karma_earned = karma_earned + :earned,"
              + " karma_pending = karma_pending + :pending WHERE id = :id",
      nativeQuery = true)
  int addKarma(@Param("id") Long id, @Param("earned") int earned, @Param("pending") int pending);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT u FROM UserEntity u WHERE u.id = :id")
  Optional<UserEntity> findByIdForUpdate(@Param("id") Long id);

  /**
   * The distinct localities that saved users belong to ({@code users.location_id} → {@code
   * locations.locality_id}). The bulletin jobs run over exactly this set, so a locality is picked
   * up automatically the day after its first user appears.
   */
  @Query(
      "SELECT DISTINCT loc.locality FROM UserEntity u JOIN u.location loc "
          + "WHERE loc.locality IS NOT NULL")
  List<Locality> findDistinctUserLocalities();

  // ---- Metrics ----

  /** All users with their saved location's locality — the base list for app version metrics. */
  @Query("SELECT u FROM UserEntity u LEFT JOIN FETCH u.location l LEFT JOIN FETCH l.locality")
  List<UserEntity> findAllWithLocality();

  @Query("SELECT COUNT(u) FROM UserEntity u WHERE u.createdAt BETWEEN :start AND :end")
  long countNewUsersBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

  @Query(
      "SELECT COUNT(DISTINCT i.userEntity.id) FROM IssueEntity i"
          + " WHERE i.createdAt BETWEEN :start AND :end")
  long countActiveUsersBetween(
      @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

  @EntityGraph(attributePaths = {"location", "location.locality"})
  @Query(
      "SELECT u FROM UserEntity u WHERE u.createdAt BETWEEN :start AND :end"
          + " ORDER BY u.createdAt DESC")
  List<UserEntity> findNewUsersBetween(
      @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

  @EntityGraph(attributePaths = {"location", "location.locality"})
  @Query(
      "SELECT DISTINCT i.userEntity FROM IssueEntity i WHERE i.createdAt BETWEEN :start AND :end")
  List<UserEntity> findActiveUsersBetween(
      @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
}
