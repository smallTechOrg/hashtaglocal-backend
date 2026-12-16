package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.dto.AppVersionsResponse;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;
import org.smalltech.hashtaglocal_backend.model.BannerKind;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.BannerState;
import org.smalltech.hashtaglocal_backend.model.BannerStatus;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerInput;
import org.smalltech.hashtaglocal_backend.model.response.ActiveBannerData;
import org.smalltech.hashtaglocal_backend.repository.AppBannerRepository;

class AppBannerServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

  private AppBannerRepository repository;
  private MetricsService metricsService;
  private AppBannerService service;

  @BeforeEach
  void setUp() {
    repository = mock(AppBannerRepository.class);
    metricsService = mock(MetricsService.class);
    service = new AppBannerService(repository, metricsService, Clock.fixed(NOW, ZoneOffset.UTC));
    when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
  }

  private static AppBannerEntity.AppBannerEntityBuilder published(long id) {
    return AppBannerEntity.builder()
        .id(id)
        .kind(BannerKind.INFO)
        .title("t" + id)
        .message("m")
        .status(BannerStatus.PUBLISHED)
        .startsAt(NOW.minusSeconds(60));
  }

  private void givenPublished(AppBannerEntity... banners) {
    when(repository.findAllByStatusOrderByDisplayOrderAscIdAsc(BannerStatus.PUBLISHED))
        .thenReturn(List.of(banners));
  }

  private static List<Long> ids(List<ActiveBannerData> banners) {
    return banners.stream().map(ActiveBannerData::id).toList();
  }

  // ---- active ----

  @Test
  void activeShowsOnlyBannersInsideTheirTimeWindow() {
    givenPublished(
        published(1).build(),
        published(2).startsAt(NOW.plusSeconds(60)).build(), // scheduled
        published(3).endsAt(NOW).build(), // just ended
        published(4).endsAt(NOW.plusSeconds(60)).build());

    assertEquals(List.of(1L, 4L), ids(service.active("1.0.24", "android")));
  }

  @Test
  void activeKeepsTheRepositoryOrder() {
    givenPublished(published(5).displayOrder(-1).build(), published(2).displayOrder(0).build());

    assertEquals(List.of(5L, 2L), ids(service.active("1.0.24", "ios")));
  }

  @Test
  void activeFiltersByPlatform() {
    givenPublished(
        published(1).platform(BannerPlatform.ANDROID).build(),
        published(2).platform(BannerPlatform.IOS).build(),
        published(3).platform(BannerPlatform.ALL).build());

    assertEquals(List.of(1L, 3L), ids(service.active("1.0.24", "ANDROID")));
    assertEquals(List.of(3L), ids(service.active("1.0.24", null)));
  }

  @Test
  void activeMaxVersionIsExclusiveAndMinVersionInclusive() {
    givenPublished(
        published(1).maxVersion("1.0.24").build(), published(2).minVersion("1.0.10").build());

    assertEquals(List.of(1L, 2L), ids(service.active("1.0.12", "android")));
    assertEquals(List.of(2L), ids(service.active("1.0.24", "android")));
    assertEquals(List.of(1L), ids(service.active("1.0.9", "android")));
    // 1.0.100 is newer than 1.0.24, not older (numeric, not text, comparison).
    assertEquals(List.of(2L), ids(service.active("1.0.100", "android")));
  }

  @Test
  void activeLeavesOutVersionLimitedBannersWhenVersionIsUnknown() {
    givenPublished(published(1).maxVersion("1.0.24").build(), published(2).build());

    assertEquals(List.of(2L), ids(service.active(null, "android")));
    assertEquals(List.of(2L), ids(service.active("  ", "android")));
  }

  // ---- publish ----

  @Test
  void publishFirstGoesAheadOfOtherBanners() {
    AppBannerEntity draft = draft(9);
    givenPublished(published(1).displayOrder(0).build(), published(2).displayOrder(1).build());

    assertEquals(-1, service.publish(9L, true).displayOrder());
    assertEquals(BannerStatus.PUBLISHED, draft.getStatus());
    assertEquals(NOW, draft.getStartsAt());
  }

  @Test
  void publishAfterGoesBehindOtherBanners() {
    draft(9);
    givenPublished(published(1).displayOrder(0).build(), published(2).displayOrder(3).build());

    assertEquals(4, service.publish(9L, false).displayOrder());
  }

  @Test
  void publishIgnoresEndedBannersWhenOrdering() {
    draft(9);
    givenPublished(published(1).displayOrder(7).endsAt(NOW.minusSeconds(1)).build());

    assertEquals(0, service.publish(9L, false).displayOrder());
  }

  @Test
  void publishRejectsAnAlreadyPublishedBanner() {
    when(repository.findById(1L)).thenReturn(Optional.of(published(1).build()));

    assertThrows(AppBannerService.BannerStateException.class, () -> service.publish(1L, false));
  }

  private AppBannerEntity draft(long id) {
    AppBannerEntity draft =
        AppBannerEntity.builder().id(id).kind(BannerKind.UPDATE).title("t").message("m").build();
    when(repository.findById(id)).thenReturn(Optional.of(draft));
    return draft;
  }

  // ---- create / state ----

  @Test
  void createRejectsAnUpsideDownVersionRange() {
    AppBannerInput input =
        new AppBannerInput(
            BannerKind.UPDATE, "t", "m", null, null, null, "1.0.24", "1.0.10", null, null, null);

    assertThrows(AppBannerService.InvalidBannerException.class, () -> service.create(input, 1L));
  }

  @Test
  void createSavesADismissibleDraftForAllPlatformsByDefault() {
    AppBannerInput input =
        new AppBannerInput(
            BannerKind.INFO, " Hi ", "Soon", "", "", null, "", null, null, null, null);

    var data = service.create(input, 1L);

    assertEquals(BannerState.DRAFT, data.state());
    assertTrue(data.dismissible());
    assertEquals(BannerPlatform.ALL, data.platform());
    assertEquals("Hi", data.title());
    assertEquals(null, data.buttonLabel());
    assertEquals(null, data.minVersion());
  }

  // ---- reach ----

  @Test
  void reachCountsUsersOnMatchingPlatformAndVersion() {
    when(metricsService.getAppVersions())
        .thenReturn(
            AppVersionsResponse.builder()
                .totalUsers(4)
                .latestVersion("1.0.24")
                .users(
                    List.of(
                        user("ANDROID", "1.0.12"),
                        user("ANDROID", "1.0.24"),
                        user("IOS", "1.0.12"),
                        user(null, null)))
                .build());

    assertEquals(1, service.reach(null, "1.0.24", BannerPlatform.ANDROID).users());
    assertEquals(2, service.reach(null, "1.0.24", null).users());
    assertEquals(4, service.reach(null, null, null).users());
  }

  private static AppVersionsResponse.UserVersion user(String platform, String version) {
    return AppVersionsResponse.UserVersion.builder().platform(platform).appVersion(version).build();
  }

  @Test
  void recordEventAddsToTheMatchingCounter() {
    when(repository.incrementSeen(7L)).thenReturn(1);
    when(repository.incrementDismissed(7L)).thenReturn(1);
    when(repository.incrementClicked(7L)).thenReturn(1);

    service.recordEvent(7L, BannerEventType.SEEN);
    service.recordEvent(7L, BannerEventType.DISMISSED);
    service.recordEvent(7L, BannerEventType.CLICKED);

    verify(repository).incrementSeen(7L);
    verify(repository).incrementDismissed(7L);
    verify(repository).incrementClicked(7L);
  }

  @Test
  void recordEventForUnknownBannerIsNotFound() {
    when(repository.incrementSeen(99L)).thenReturn(0);

    assertThrows(
        AppBannerService.BannerNotFoundException.class,
        () -> service.recordEvent(99L, BannerEventType.SEEN));
  }

  @Test
  void listShowsTheStoredCounts() {
    AppBannerEntity b = published(1).seenCount(40).dismissedCount(5).clickedCount(12).build();
    when(repository.findAllByOrderByIdDesc()).thenReturn(List.of(b));

    var data = service.list().get(0);

    assertEquals(40, data.seenCount());
    assertEquals(5, data.dismissedCount());
    assertEquals(12, data.clickedCount());
  }
}
