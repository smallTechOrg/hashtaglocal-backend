package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.smalltech.hashtaglocal_backend.dto.AppVersionsResponse;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;
import org.smalltech.hashtaglocal_backend.model.BannerKind;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.BannerState;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerInput;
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

  private static AppBannerEntity.AppBannerEntityBuilder active(long id) {
    return AppBannerEntity.builder()
        .id(id)
        .kind(BannerKind.INFO)
        .title("t" + id)
        .message("m")
        .active(true)
        .startsAt(NOW.minusSeconds(60));
  }

  private void givenActive(AppBannerEntity banner) {
    when(repository.findFirstByActiveTrue()).thenReturn(Optional.ofNullable(banner));
  }

  private Long shown(String version, String platform) {
    return service.active(version, platform).map(b -> b.id()).orElse(null);
  }

  // ---- active ----

  @Test
  void activeShowsTheActiveBannerOnlyInsideItsTimeWindow() {
    givenActive(active(1).build());
    assertEquals(1L, shown("1.0.24", "android"));

    givenActive(active(2).startsAt(NOW.plusSeconds(60)).build()); // scheduled
    assertEquals(null, shown("1.0.24", "android"));

    givenActive(active(3).endsAt(NOW).build()); // just ended
    assertEquals(null, shown("1.0.24", "android"));
  }

  @Test
  void activeShowsNothingWhenNoBannerIsActive() {
    givenActive(null);

    assertEquals(null, shown("1.0.24", "android"));
  }

  @Test
  void activeFiltersByPlatform() {
    givenActive(active(1).platform(BannerPlatform.ANDROID).build());
    assertEquals(1L, shown("1.0.24", "ANDROID"));
    assertEquals(null, shown("1.0.24", "ios"));
    assertEquals(null, shown("1.0.24", null));

    givenActive(active(3).platform(BannerPlatform.ALL).build());
    assertEquals(3L, shown("1.0.24", null));
  }

  @Test
  void activeMaxVersionIsExclusiveAndMinVersionInclusive() {
    givenActive(active(1).maxVersion("1.0.24").build());
    assertEquals(1L, shown("1.0.12", "android"));
    assertEquals(null, shown("1.0.24", "android"));
    // 1.0.100 is newer than 1.0.24, not older (numeric, not text, comparison).
    assertEquals(null, shown("1.0.100", "android"));

    givenActive(active(2).minVersion("1.0.10").build());
    assertEquals(2L, shown("1.0.10", "android"));
    assertEquals(null, shown("1.0.9", "android"));
  }

  @Test
  void activeLeavesOutAVersionLimitedBannerWhenVersionIsUnknown() {
    givenActive(active(1).maxVersion("1.0.24").build());
    assertEquals(null, shown(null, "android"));
    assertEquals(null, shown("  ", "android"));

    givenActive(active(2).build());
    assertEquals(2L, shown(null, "android"));
  }

  // ---- activate / deactivate / delete ----

  @Test
  void activateTurnsOffTheOtherBannersFirstAndStartsNow() {
    AppBannerEntity off = off(9);

    var data = service.activate(9L);

    InOrder order = inOrder(repository);
    order.verify(repository).deactivateAllExcept(9L);
    order.verify(repository).save(off);
    assertTrue(off.isActive());
    assertEquals(NOW, off.getStartsAt());
    assertEquals(BannerState.LIVE, data.state());
  }

  @Test
  void activateKeepsAFutureStart() {
    AppBannerEntity off = off(9);
    off.setStartsAt(NOW.plusSeconds(3600));

    assertEquals(BannerState.SCHEDULED, service.activate(9L).state());
  }

  @Test
  void activateRejectsABannerWhoseEndHasPassed() {
    off(9).setEndsAt(NOW.minusSeconds(1));

    assertThrows(AppBannerService.InvalidBannerException.class, () -> service.activate(9L));
    verify(repository, never()).deactivateAllExcept(any());
  }

  @Test
  void deactivateTurnsTheBannerOff() {
    AppBannerEntity b = active(4).build();
    when(repository.findById(4L)).thenReturn(Optional.of(b));

    assertEquals(BannerState.OFF, service.deactivate(4L).state());
    assertFalse(b.isActive());
  }

  @Test
  void deleteRefusesTheActiveBanner() {
    when(repository.findById(4L)).thenReturn(Optional.of(active(4).build()));

    assertThrows(AppBannerService.BannerStateException.class, () -> service.delete(4L));
  }

  @Test
  void deleteRemovesABannerThatIsOff() {
    AppBannerEntity b = off(9);

    service.delete(9L);

    verify(repository).delete(b);
  }

  private AppBannerEntity off(long id) {
    AppBannerEntity banner =
        AppBannerEntity.builder().id(id).kind(BannerKind.UPDATE).title("t").message("m").build();
    when(repository.findById(id)).thenReturn(Optional.of(banner));
    return banner;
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
  void createSavesADismissibleBannerTurnedOffForAllPlatformsByDefault() {
    AppBannerInput input =
        new AppBannerInput(
            BannerKind.INFO, " Hi ", "Soon", "", "", null, "", null, null, null, null);

    var data = service.create(input, 1L);

    assertEquals(BannerState.OFF, data.state());
    assertFalse(data.isActive());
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
  void recordEventForABannerThatIsOffIsIgnoredNotNotFound() {
    // The counter queries only match the active banner, so nothing is updated.
    when(repository.incrementClicked(8L)).thenReturn(0);
    when(repository.existsById(8L)).thenReturn(true);

    service.recordEvent(8L, BannerEventType.CLICKED);

    verify(repository).incrementClicked(8L);
  }

  // ---- update ----

  @Test
  void updateRejectsAnEndBeforeTheStartAnActiveBannerKeeps() {
    AppBannerEntity scheduled = active(6).startsAt(NOW.plusSeconds(3600)).build();
    when(repository.findById(6L)).thenReturn(Optional.of(scheduled));
    AppBannerInput endOnly =
        new AppBannerInput(
            BannerKind.INFO,
            "t",
            "m",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            NOW.plusSeconds(1800));

    assertThrows(AppBannerService.InvalidBannerException.class, () -> service.update(6L, endOnly));
  }

  @Test
  void updateKeepsTheActiveBannersStartWhenStartsAtIsEmpty() {
    Instant start = NOW.plusSeconds(3600);
    AppBannerEntity scheduled = active(6).startsAt(start).build();
    when(repository.findById(6L)).thenReturn(Optional.of(scheduled));
    AppBannerInput endOnly =
        new AppBannerInput(
            BannerKind.INFO,
            "t",
            "m",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            NOW.plusSeconds(7200));

    var data = service.update(6L, endOnly);

    assertEquals(start, data.startsAt());
    assertEquals(NOW.plusSeconds(7200), data.endsAt());
  }

  @Test
  void listShowsTheStoredCounts() {
    AppBannerEntity b = active(1).seenCount(40).dismissedCount(5).clickedCount(12).build();
    when(repository.findAllByOrderByIdDesc()).thenReturn(List.of(b));

    var data = service.list().get(0);

    assertEquals(40, data.seenCount());
    assertEquals(5, data.dismissedCount());
    assertEquals(12, data.clickedCount());
  }
}
