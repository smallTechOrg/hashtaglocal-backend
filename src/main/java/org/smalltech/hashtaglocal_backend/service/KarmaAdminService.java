package org.smalltech.hashtaglocal_backend.service;

import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.KarmaTransactionEntity;
import org.smalltech.hashtaglocal_backend.model.response.AdminKarmaTransactionData;
import org.smalltech.hashtaglocal_backend.model.response.AdminKarmaTransactionPage;
import org.smalltech.hashtaglocal_backend.repository.KarmaTransactionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only karma log for the ops portal. */
@Service
@RequiredArgsConstructor
public class KarmaAdminService {

  private static final int MAX_PAGE_SIZE = 200;

  private final KarmaTransactionRepository karmaTransactionRepository;

  /** Newest first; optionally only one user's transactions. */
  @Transactional(readOnly = true)
  public AdminKarmaTransactionPage list(Long userId, int page, int size) {
    int safePage = Math.max(page, 0);
    int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
    PageRequest pageable = PageRequest.of(safePage, safeSize);

    Page<KarmaTransactionEntity> result =
        userId == null
            ? karmaTransactionRepository.findAllByOrderByCreatedAtDescIdDesc(pageable)
            : karmaTransactionRepository.findByUserEntityIdOrderByCreatedAtDescIdDesc(
                userId, pageable);

    return AdminKarmaTransactionPage.builder()
        .items(result.getContent().stream().map(KarmaAdminService::toData).toList())
        .page(safePage)
        .size(safeSize)
        .total(result.getTotalElements())
        .build();
  }

  private static AdminKarmaTransactionData toData(KarmaTransactionEntity t) {
    return AdminKarmaTransactionData.builder()
        .id(t.getId())
        .userId(t.getUserEntity().getId())
        .username(t.getUserEntity().getUsername())
        .points(t.getPoints())
        .type(t.getType().name())
        .status(t.getStatus().name())
        .referenceActionId(t.getReferenceAction() == null ? null : t.getReferenceAction().getId())
        .createdAt(t.getCreatedAt())
        .build();
  }
}
