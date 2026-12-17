package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.KarmaTransactionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionStatus;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionType;
import org.smalltech.hashtaglocal_backend.model.response.AdminKarmaTransactionPage;
import org.smalltech.hashtaglocal_backend.repository.KarmaTransactionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

/** The ops karma log maps transactions to rows, filters by user, and caps the page size. */
@ExtendWith(MockitoExtension.class)
class KarmaAdminServiceTest {

  @Mock private KarmaTransactionRepository repository;
  @InjectMocks private KarmaAdminService service;

  private KarmaTransactionEntity txn() {
    UserEntity user = new UserEntity();
    user.setId(7L);
    user.setUsername("asha");
    return KarmaTransactionEntity.builder()
        .id(1L)
        .userEntity(user)
        .points(5)
        .type(KarmaTransactionType.REPORT)
        .status(KarmaTransactionStatus.EARNED)
        .build();
  }

  @Test
  void mapsRowsAndLeavesReferenceNullWhenThereIsNone() {
    Page<KarmaTransactionEntity> page = new PageImpl<>(List.of(txn()), PageRequest.of(0, 50), 1);
    when(repository.findAllByOrderByCreatedAtDescIdDesc(any(Pageable.class))).thenReturn(page);

    AdminKarmaTransactionPage result = service.list(null, 0, 50);

    assertEquals(1, result.getTotal());
    assertEquals("asha", result.getItems().get(0).getUsername());
    assertEquals("REPORT", result.getItems().get(0).getType());
    assertEquals("EARNED", result.getItems().get(0).getStatus());
    assertNull(result.getItems().get(0).getReferenceActionId());
  }

  @Test
  void userFilterUsesTheUserQueryAndSizeIsCapped() {
    when(repository.findByUserEntityIdOrderByCreatedAtDescIdDesc(any(), any(Pageable.class)))
        .thenReturn(new PageImpl<>(List.of()));

    service.list(7L, -3, 100000);

    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    verify(repository).findByUserEntityIdOrderByCreatedAtDescIdDesc(any(), pageable.capture());
    assertEquals(0, pageable.getValue().getPageNumber());
    assertEquals(200, pageable.getValue().getPageSize());
    verify(repository, never()).findAllByOrderByCreatedAtDescIdDesc(any());
  }
}
