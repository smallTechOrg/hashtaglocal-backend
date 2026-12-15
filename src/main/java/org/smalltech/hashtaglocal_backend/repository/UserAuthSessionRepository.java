package org.smalltech.hashtaglocal_backend.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserAuthSessionRepository extends JpaRepository<UserAuthSessionEntity, Long> {

  /** Fetches the session along with the user (including role) in a single query. */
  @EntityGraph(attributePaths = {"user"})
  Optional<UserAuthSessionEntity> findByAccessToken(String accessToken);

  /**
   * The id of the session holding this refresh token. Only the id, so that the session entity is
   * first loaded by {@link #findByIdForUpdate}, under the lock.
   */
  @Query("SELECT s.id FROM UserAuthSessionEntity s WHERE s.refreshToken = :refreshToken")
  Optional<Long> findIdByRefreshToken(@Param("refreshToken") String refreshToken);

  /**
   * The id of the session whose previous (just replaced) refresh token this is. Only the id, for
   * the same reason as {@link #findIdByRefreshToken}.
   */
  @Query("SELECT s.id FROM UserAuthSessionEntity s WHERE s.previousRefreshToken = :refreshToken")
  Optional<Long> findIdByPreviousRefreshToken(@Param("refreshToken") String refreshToken);

  /**
   * Sets Postgres's lock_timeout (milliseconds) for the current transaction only (set_config's
   * is_local), so it is reset at commit or rollback and never left on a pooled connection. Must be
   * called inside a transaction, before {@link #findByIdForUpdate}.
   */
  @Query(value = "SELECT set_config('lock_timeout', :millis, true)", nativeQuery = true)
  String setLockTimeoutForTransaction(@Param("millis") String millis);

  /**
   * Loads the session and locks its row (SELECT ... FOR UPDATE) until the transaction ends, so that
   * concurrent refreshes of one session run one after the other. Must be called inside a
   * transaction.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT s FROM UserAuthSessionEntity s WHERE s.id = :id")
  Optional<UserAuthSessionEntity> findByIdForUpdate(@Param("id") Long id);

  /** Revokes every active login session after the user initiates account deletion. */
  @Modifying
  @Query("update UserAuthSessionEntity s set s.isActive = false where s.user.id = :userId")
  int deactivateAllByUserId(@Param("userId") Long userId);

  /** Returns non-null notification tokens for all active sessions belonging to this user. */
  @Query(
      "SELECT DISTINCT s.notificationToken FROM UserAuthSessionEntity s "
          + "WHERE s.user.id = :userId AND s.isActive = true AND s.notificationToken IS NOT NULL")
  List<String> findActiveNotificationTokensByUserId(@Param("userId") Long userId);

  /** Returns distinct non-null notification tokens across every active session — for broadcasts. */
  @Query(
      "SELECT DISTINCT s.notificationToken FROM UserAuthSessionEntity s "
          + "WHERE s.isActive = true AND s.notificationToken IS NOT NULL")
  List<String> findAllActiveNotificationTokens();

  /**
   * Returns distinct non-null notification tokens of active sessions whose user's saved location
   * belongs to the locality — the audience of that locality's bulletin.
   */
  @Query(
      "SELECT DISTINCT s.notificationToken FROM UserAuthSessionEntity s "
          + "WHERE s.isActive = true AND s.notificationToken IS NOT NULL "
          + "AND s.user.location.locality.id = :localityId")
  List<String> findActiveNotificationTokensByLocalityId(@Param("localityId") Long localityId);

  /**
   * Same as {@link #findActiveNotificationTokensByLocalityId}, minus the sessions of one user — the
   * audience of a chat post or issue update, without its author.
   */
  @Query(
      "SELECT DISTINCT s.notificationToken FROM UserAuthSessionEntity s "
          + "WHERE s.isActive = true AND s.notificationToken IS NOT NULL "
          + "AND s.user.location.locality.id = :localityId "
          + "AND s.user.id <> :excludedUserId")
  List<String> findActiveNotificationTokensByLocalityIdExcludingUser(
      @Param("localityId") Long localityId, @Param("excludedUserId") Long excludedUserId);

  /** Nulls out a stale notification token reported back by FCM. */
  @Modifying
  @Query(
      "UPDATE UserAuthSessionEntity s SET s.notificationToken = NULL "
          + "WHERE s.notificationToken = :token")
  int clearNotificationToken(@Param("token") String token);

  /**
   * Clears this notification token from every session but the given one, whoever's they are, so
   * that one device is reached through one session only (sessions remain active). Each device has
   * its own token, so the user's other devices keep theirs.
   */
  @Modifying
  @Query(
      "UPDATE UserAuthSessionEntity s SET s.notificationToken = NULL "
          + "WHERE s.notificationToken = :token AND s.id <> :keepSessionId")
  int clearNotificationTokenFromOtherSessions(
      @Param("token") String token, @Param("keepSessionId") Long keepSessionId);

  /**
   * Clears the notification token on this user's other sessions from the same device, which hold an
   * older token after a reinstall or a token rotation (sessions remain active). Other devices have
   * a different device id, so they keep their tokens.
   */
  @Modifying
  @Query(
      "UPDATE UserAuthSessionEntity s SET s.notificationToken = NULL "
          + "WHERE s.user.id = :userId AND s.deviceId = :deviceId AND s.id <> :keepSessionId")
  int clearNotificationTokenFromSameDeviceSessions(
      @Param("userId") Long userId,
      @Param("deviceId") String deviceId,
      @Param("keepSessionId") Long keepSessionId);

  // ---- Metrics ----

  /** First session ever created for a user — used to determine signup platform. */
  Optional<UserAuthSessionEntity> findFirstByUser_IdOrderByCreatedAtAsc(Long userId);

  /**
   * Every session with its user, including sessions whose app never reported a version (apps before
   * 1.0.10) — for the app version list on the Ops Dashboard.
   */
  @Query("SELECT s FROM UserAuthSessionEntity s JOIN FETCH s.user")
  List<UserAuthSessionEntity> findAllWithUser();

  // ---- Session cap ----

  /** Returns active session IDs for a user, oldest first — used to enforce the per-user cap. */
  @Query(
      "SELECT s.id FROM UserAuthSessionEntity s "
          + "WHERE s.user.id = :userId AND s.isActive = true "
          + "ORDER BY s.createdAt ASC")
  List<Long> findActiveSessionIdsByUserIdOrderByCreatedAsc(@Param("userId") Long userId);

  /** Bulk-deactivates sessions by ID. Used to evict the oldest sessions when the cap is hit. */
  @Modifying
  @Query("UPDATE UserAuthSessionEntity s SET s.isActive = false WHERE s.id IN :ids")
  int deactivateByIds(@Param("ids") List<Long> ids);

  // ---- Cleanup ----

  /**
   * Deletes sessions whose refresh token expired before the given epoch-second cutoff. Safe to
   * delete: an expired refresh token can never be used to authenticate again.
   */
  @Modifying
  @Query(
      "DELETE FROM UserAuthSessionEntity s "
          + "WHERE s.refreshTokenExpiryTs IS NOT NULL AND s.refreshTokenExpiryTs < :cutoffEpochSeconds")
  int deleteByRefreshTokenExpiredBefore(@Param("cutoffEpochSeconds") long cutoffEpochSeconds);

  /**
   * Deletes inactive sessions that have not been touched in a long time. Catches rows deactivated
   * by account deletion or manual revocation.
   */
  @Modifying
  @Query(
      "DELETE FROM UserAuthSessionEntity s " + "WHERE s.isActive = false AND s.updatedAt < :cutoff")
  int deleteInactiveSessionsOlderThan(@Param("cutoff") LocalDateTime cutoff);
}
