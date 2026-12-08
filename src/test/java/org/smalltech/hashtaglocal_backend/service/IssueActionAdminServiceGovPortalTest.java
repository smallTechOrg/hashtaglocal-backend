package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.GovPortalEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.model.GovPortalData;
import org.smalltech.hashtaglocal_backend.model.PortalEnum;
import org.smalltech.hashtaglocal_backend.repository.GovPortalRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;

/** The Ops History list's BBMP state: each issue's gov portal complaints, read in batches. */
class IssueActionAdminServiceGovPortalTest {

  private GovPortalRepository govPortal;
  private IssueActionAdminService service;

  @BeforeEach
  void setUp() {
    govPortal = mock(GovPortalRepository.class);
    service =
        new IssueActionAdminService(
            mock(IssueActionRepository.class),
            mock(IssueRepository.class),
            mock(UserRepository.class),
            mock(KarmaService.class),
            mock(ApplicationEventPublisher.class),
            govPortal);
  }

  private static GovPortalEntity complaint(long issueId, String trackingId, int day) {
    return GovPortalEntity.builder()
        .issueEntity(IssueEntity.builder().id(issueId).build())
        .trackingId(trackingId)
        .portal(PortalEnum.SMARTONEBLR)
        .url("https://portal/" + trackingId)
        .status("OPEN")
        .createdAt(LocalDateTime.of(2026, 12, day, 10, 0))
        .updatedAt(LocalDateTime.of(2026, 12, day, 10, 0))
        .build();
  }

  @Test
  void groupsEachIssuesComplaintsOldestFirst() {
    when(govPortal.findByIssueIds(anyCollection()))
        .thenReturn(
            List.of(complaint(7, "300", 5), complaint(8, "200", 2), complaint(7, "100", 1)));

    Map<Long, List<GovPortalData>> byIssue = service.getGovPortalData(List.of(7L, 8L, 7L, 9L));

    assertThat(byIssue).containsOnlyKeys(7L, 8L);
    assertThat(byIssue.get(7L))
        .extracting(GovPortalData::getTrackingId)
        .containsExactly("100", "300");
    assertThat(byIssue.get(8L).get(0).getPortalName()).isEqualTo("SMARTONEBLR");
  }

  @Test
  void readsManyIssuesInChunks() {
    when(govPortal.findByIssueIds(anyCollection())).thenReturn(List.of());
    List<Long> ids =
        LongStream.rangeClosed(1, IssueActionAdminService.ISSUE_IDS_PER_QUERY + 1).boxed().toList();

    assertThat(service.getGovPortalData(ids)).isEmpty();
    verify(govPortal, times(2)).findByIssueIds(anyCollection());
  }

  @Test
  void noIssuesNeedNoQuery() {
    assertThat(service.getGovPortalData(List.of())).isEmpty();
    verify(govPortal, times(0)).findByIssueIds(anyCollection());
  }
}
