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
import org.smalltech.hashtaglocal_backend.model.enums.BannerKind;
import org.smalltech.hashtaglocal_backend.model.enums.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.enums.BannerState;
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
  void activateWithAFutureStartWaitsAndLeavesTheActiveBannerAlone() {
    AppBannerEntity off = off(9);
    off.setStartsAt(NOW.plusSeconds(3600));

    var data = service.activate(9L);

    assertEquals(BannerState.SCHEDULED, data.state());
    assertTrue(off.isScheduled());
    assertFalse(off.isActive());
    verify(repository).unscheduleAllExcept(9L);
    verify(repository, never()).deactivateAllExcept(any());
  }

  @Test
  void activeTakesOverWhenTheWaitingBannersStartHasCome() {
    AppBannerEntity waiting = off(9);
    waiting.setScheduled(true);
    waiting.setStartsAt(NOW.minusSeconds(1));
    when(repository.findFirstByScheduledTrue()).thenReturn(Optional.of(waiting));
    when(repository.findFirstByActiveTrue()).thenReturn(Optional.of(waiting));

    assertEquals(9L, shown("1.0.24", "android"));

    InOrder order = inOrder(repository);
    order.verify(repository).deactivateAllExcept(9L);
    order.verify(repository).save(waiting);
    assertTrue(waiting.isActive());
    assertFalse(waiting.isScheduled());
  }

  @Test
  void activeLeavesAWaitingBannerWaitingBeforeItsStart() {
    AppBannerEntity waiting = off(9);
    waiting.setScheduled(true);
    waiting.setStartsAt(NOW.plusSeconds(60));
    when(repository.findFirstByScheduledTrue()).thenReturn(Optional.of(waiting));
    givenActive(active(1).build());

    assertEquals(1L, shown("1.0.24", "android"));
    verify(repository, never()).deactivateAllExcept(any());
    assertTrue(waiting.isScheduled());
  }

  @Test
  void aWaitingBannerPastItsEndIsDroppedNotShown() {
    AppBannerEntity waiting = off(9);
    waiting.setScheduled(true);
    waiting.setStartsAt(NOW.minusSeconds(120));
    waiting.setEndsAt(NOW.minusSeconds(60));
    when(repository.findFirstByScheduledTrue()).thenReturn(Optional.of(waiting));
    givenActive(active(1).build());

    assertEquals(1L, shown("1.0.24", "android"));
    assertFalse(waiting.isScheduled());
    assertFalse(waiting.isActive());
  }

  /** A waiting banner 7 whose start has passed but that nobody has read yet. */
  private AppBannerEntity givenOverdueWaiting() {
    AppBannerEntity s = off(7);
    s.setScheduled(true);
    s.setStartsAt(NOW.minusSeconds(60));
    when(repository.findFirstByScheduledTrue()).thenReturn(Optional.of(s));
    return s;
  }

  @Test
  void activatePromotesAnOverdueWaitingBannerFirstSoItCannotReplaceTheNewOneLater() {
    AppBannerEntity s = givenOverdueWaiting();
    AppBannerEntity z = off(9);

    service.activate(9L);

    InOrder order = inOrder(repository);
    order.verify(repository).deactivateAllExcept(7L); // S takes over first
    order.verify(repository).deactivateAllExcept(9L); // then Z replaces S
    assertTrue(z.isActive());
    assertFalse(s.isScheduled());
  }

  @Test
  void updatePromotesAnOverdueWaitingBannerFirst() {
    givenOverdueWaiting();
    off(9);

    service.update(
        9L,
        new AppBannerInput(
            BannerKind.INFO, "t", "m", null, null, null, null, null, null, null, null));

    verify(repository).deactivateAllExcept(7L);
  }

  @Test
  void deactivatePromotesAnOverdueWaitingBannerFirst() {
    givenOverdueWaiting();
    AppBannerEntity live = active(4).build();
    when(repository.findById(4L)).thenReturn(Optional.of(live));

    service.deactivate(4L);

    verify(repository).deactivateAllExcept(7L);
    assertFalse(live.isActive());
  }

  @Test
  void anActiveBannerPastItsEndIsTurnedOffAndListedAsOff() {
    AppBannerEntity ended =
        active(4).startsAt(NOW.minusSeconds(3600)).endsAt(NOW.minusSeconds(60)).build();
    when(repository.findFirstByActiveTrue()).thenReturn(Optional.of(ended));
    when(repository.findAllByOrderByIdDesc()).thenReturn(List.of(ended));

    var listed = service.list();

    assertFalse(ended.isActive());
    assertEquals(BannerState.OFF, listed.get(0).state());
    verify(repository).save(ended);
  }

  @Test
  void turningABannerOffKeepsItsStartAndRecordsWhenItEnded() {
    AppBannerEntity b = active(4).startsAt(NOW.minusSeconds(3600)).build();
    when(repository.findById(4L)).thenReturn(Optional.of(b));

    var data = service.deactivate(4L);

    assertEquals(NOW.minusSeconds(3600), data.startsAt());
    assertEquals(NOW, data.endsAt());
  }

  @Test
  void turningOffKeepsAnEndThatHasAlreadyPassed() {
    AppBannerEntity b =
        active(4).startsAt(NOW.minusSeconds(3600)).endsAt(NOW.minusSeconds(60)).build();
    when(repository.findById(4L)).thenReturn(Optional.of(b));

    assertEquals(NOW.minusSeconds(60), service.deactivate(4L).endsAt());
  }

  @Test
  void cancellingAScheduleLeavesItsTimesAlone() {
    AppBannerEntity waiting = off(9);
    waiting.setScheduled(true);
    waiting.setStartsAt(NOW.plusSeconds(3600));

    var data = service.deactivate(9L);

    assertEquals(NOW.plusSeconds(3600), data.startsAt());
    assertEquals(null, data.endsAt());
  }

  @Test
  void activeBannerCarriesItsStartSoThePhoneCanTellShowingsApart() {
    givenActive(active(1).startsAt(NOW.minusSeconds(60)).build());

    assertEquals(
        NOW.minusSeconds(60), service.active("1.0.24", "android").orElseThrow().startsAt());
  }

  @Test
  void deactivateCancelsAWaitingBanner() {
    AppBannerEntity waiting = off(9);
    waiting.setScheduled(true);

    assertEquals(BannerState.OFF, service.deactivate(9L).state());
    assertFalse(waiting.isScheduled());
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
            BannerKind.INFO, " Hi ", "Soon", null, "", null, "", null, null, null, null);

    var data = service.create(input, 1L);

    assertEquals(BannerState.OFF, data.state());
    assertFalse(data.isActive());
    assertTrue(data.dismissible());
    assertEquals(BannerPlatform.ALL, data.platform());
    assertEquals("Hi", data.title());
    assertEquals(null, data.buttonLabel());
    assertEquals(null, data.minVersion());
  }

  @Test
  void createKeepsButtonTextOnlyWhenTheUpdateButtonIsOn() {
    var on =
        service.create(
            new AppBannerInput(
                BannerKind.INFO, "t", "m", true, "Get it", null, null, null, null, null, null),
            1L);
    var off =
        service.create(
            new AppBannerInput(
                BannerKind.UPDATE, "t", "m", false, "Get it", null, null, null, null, null, null),
            1L);

    assertTrue(on.showUpdateButton());
    assertEquals("Get it", on.buttonLabel());
    assertFalse(off.showUpdateButton());
    assertEquals(null, off.buttonLabel());
  }

  private static AppBannerInput withStart(Instant startsAt) {
    return new AppBannerInput(
        BannerKind.INFO, "t", "m", null, null, null, null, null, null, startsAt, null);
  }

  @Test
  void createRejectsAStartInThePast() {
    assertThrows(
        AppBannerService.InvalidBannerException.class,
        () -> service.create(withStart(NOW.minusSeconds(3600)), 1L));
  }

  @Test
  void createAcceptsAFutureStartAndTheCurrentMinute() {
    assertEquals(
        NOW.plusSeconds(3600), service.create(withStart(NOW.plusSeconds(3600)), 1L).startsAt());
    // The form sends minutes, so 10:00:00 still counts as now at 10:00:00.
    assertEquals(NOW, service.create(withStart(NOW), 1L).startsAt());
  }

  @Test
  void updateRejectsAPastStartOnABannerThatIsNotLive() {
    off(9);
    AppBannerEntity waiting = off(8);
    waiting.setScheduled(true);
    waiting.setStartsAt(NOW.plusSeconds(3600));

    assertThrows(
        AppBannerService.InvalidBannerException.class,
        () -> service.update(9L, withStart(NOW.minusSeconds(3600))));
    assertThrows(
        AppBannerService.InvalidBannerException.class,
        () -> service.update(8L, withStart(NOW.minusSeconds(3600))));
  }

  @Test
  void updateKeepsTheLiveBannersOwnPastStart() {
    Instant start = NOW.minusSeconds(3600).plusMillis(250);
    AppBannerEntity live = active(6).startsAt(start).build();
    when(repository.findById(6L)).thenReturn(Optional.of(live));

    // The exact value, and the value cut to the minute that the Ops form sends back.
    assertEquals(start, service.update(6L, withStart(start)).startsAt());
    assertEquals(
        start.truncatedTo(java.time.temporal.ChronoUnit.MINUTES),
        service
            .update(6L, withStart(start.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)))
            .startsAt());
  }

  @Test
  void updateRejectsAFutureStartOnTheLiveBanner() {
    AppBannerEntity live = active(6).build();
    when(repository.findById(6L)).thenReturn(Optional.of(live));

    assertThrows(
        AppBannerService.InvalidBannerException.class,
        () -> service.update(6L, withStart(NOW.plusSeconds(3600))));
  }

  @Test
  void updateRejectsChangingTheLiveBannersStartToAnotherPastTime() {
    AppBannerEntity live = active(6).startsAt(NOW.minusSeconds(3600)).build();
    when(repository.findById(6L)).thenReturn(Optional.of(live));

    assertThrows(
        AppBannerService.InvalidBannerException.class,
        () -> service.update(6L, withStart(NOW.minusSeconds(7200))));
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
}
