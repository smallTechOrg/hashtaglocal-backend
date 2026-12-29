package org.smalltech.hashtaglocal_backend.repository;

import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.entity.UserAuthProviderEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface UserAuthProviderRepository extends JpaRepository<UserAuthProviderEntity, Long> {
  Optional<UserAuthProviderEntity> findByProviderTypeAndProviderUserId(
      String providerType, String providerUserId);

  /** Fetches the provider email to include in the internal deletion notification email. */
  Optional<UserAuthProviderEntity> findFirstByUserIdOrderByIdAsc(Long userId);

  /** Sign-in addresses, oldest first, without the users who asked for their account's deletion. */
  @Query(
      """
      SELECT p.email FROM UserAuthProviderEntity p
      WHERE p.email IS NOT NULL
        AND NOT EXISTS (
          SELECT 1 FROM AccountDeletionRequestEntity d
          WHERE d.user = p.user
            AND d.status <> org.smalltech.hashtaglocal_backend.model.AccountDeletionRequestStatus.CANCELLED)
      ORDER BY p.id
      """)
  List<String> findEmailsOfUsersWhoStay();
}
