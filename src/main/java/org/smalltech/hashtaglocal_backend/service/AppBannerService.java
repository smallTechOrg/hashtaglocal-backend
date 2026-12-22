package org.smalltech.hashtaglocal_backend.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.dto.AppVersionsResponse;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.enums.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.enums.BannerState;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerInput;
import org.smalltech.hashtaglocal_backend.model.response.ActiveBannerData;
import org.smalltech.hashtaglocal_backend.model.response.AppBannerData;
import org.smalltech.hashtaglocal_backend.model.response.BannerReachData;
import org.smalltech.hashtaglocal_backend.repository.AppBannerRepository;
import org.smalltech.hashtaglocal_backend.util.AppVersionUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * In-app banners ({@code app_banners}): which ones a phone should show, the Ops Dashboard's CRUD,
 * turn on / turn off (one banner active at a time, one more may wait for its start time) and reach
 * estimates.
 */
@Service
public class AppBannerService {

  private final AppBannerRepository repository;
  private final MetricsService metricsService;
  private final Clock clock;

  @Autowired
  public AppBannerService(AppBannerRepository repository, MetricsService metricsService) {
    this(repository, metricsService, Clock.systemUTC());
  }

  AppBannerService(AppBannerRepository repository, MetricsService metricsService, Clock clock) {
    this.repository = repository;
    this.metricsService = metricsService;
    this.clock = clock;
  }

  /** No banner with this id. */
  public static class BannerNotFoundException extends RuntimeException {
    public BannerNotFoundException(Long id) {
      super("Banner not found: " + id);
    }
  }

  /** The request is valid JSON but not a valid banner (400). */
  public static class InvalidBannerException extends RuntimeException {
    public InvalidBannerException(String message) {
      super(message);
    }
  }

  /** The banner is in a state that does not allow this (409). */
  public static class BannerStateException extends RuntimeException {
    public BannerStateException(String message) {
      super(message);
    }
  }

  // ---------------------------------------------------------------------------
  // The app
  // ---------------------------------------------------------------------------

  /**
   * The banner a phone on {@code version} / {@code platform} should show now: the active banner,
   * when it is inside its time window and meant for this phone; otherwise none. A banner with a
   * version range is not shown when the version is unknown.
   */
  @Transactional
  public Optional<ActiveBannerData> active(String version, String platform) {
    Instant now = clock.instant();
    promoteDueBanner(now);
    String v = AppVersionUtil.sanitize(version);
    return repository
        .findFirstByActiveTrue()
        .filter(b -> b.stateAt(now) == BannerState.LIVE)
        .filter(b -> b.getPlatform().includes(platform))
        .filter(b -> inVersionRange(b, v))
        .map(ActiveBannerData::from);
  }

  static boolean inVersionRange(AppBannerEntity b, String version) {
    boolean hasMin = b.getMinVersion() != null;
    boolean hasMax = b.getMaxVersion() != null;
    if (!hasMin && !hasMax) {
      return true;
    }
    if (version == null) {
      return false;
    }
    if (hasMin && AppVersionUtil.compare(version, b.getMinVersion()) < 0) {
      return false;
    }
    return !hasMax || AppVersionUtil.compare(version, b.getMaxVersion()) < 0;
  }

  // ---------------------------------------------------------------------------
  // Ops
  // ---------------------------------------------------------------------------

  /** Every banner, newest first, with its state now. */
  @Transactional
  public List<AppBannerData> list() {
    Instant now = clock.instant();
    promoteDueBanner(now);
    return repository.findAllByOrderByIdDesc().stream()
        .map(b -> AppBannerData.from(b, now))
        .toList();
  }

  /** Saves a new banner, turned off. */
  @Transactional
  public AppBannerData create(AppBannerInput input, Long adminUserId) {
    AppBannerEntity banner = new AppBannerEntity();
    apply(banner, input);
    banner.setActive(false);
    banner.setCreatedBy(adminUserId);
    return toData(repository.save(banner));
  }

  /** Edits a banner, on or off. An active banner's change reaches phones at their next refresh. */
  @Transactional
  public AppBannerData update(Long id, AppBannerInput input) {
    promoteDueBanner(clock.instant());
    AppBannerEntity banner = find(id);
    apply(banner, input);
    return toData(repository.save(banner));
  }

  /**
   * Turns a banner on. With no start time, or one that has passed, it becomes the one active banner
   * now: the banner active before it, if any, is turned off in the same transaction (an empty
   * starts_at becomes now). With a start time ahead, it waits instead and the active banner keeps
   * showing until then; a banner already waiting is replaced.
   */
  @Transactional
  public AppBannerData activate(Long id) {
    Instant now = clock.instant();
    promoteDueBanner(now);
    AppBannerEntity banner = find(id);
    if (banner.getEndsAt() != null && !banner.getEndsAt().isAfter(now)) {
      throw new InvalidBannerException("ends_at has already passed; change it first");
    }
    if (banner.getStartsAt() != null && banner.getStartsAt().isAfter(now)) {
      repository.unscheduleAllExcept(id);
      banner.setScheduled(true);
      return toData(repository.save(banner));
    }
    repository.deactivateAllExcept(id);
    if (banner.getStartsAt() == null) {
      banner.setStartsAt(now);
    }
    banner.setScheduled(false);
    banner.setActive(true);
    return toData(repository.save(banner));
  }

  /**
   * Turns a banner off (or cancels it while it waits): the app stops showing it. Ops keeps it as
   * history and does not turn it on again.
   */
  @Transactional
  public AppBannerData deactivate(Long id) {
    Instant now = clock.instant();
    promoteDueBanner(now);
    AppBannerEntity banner = find(id);
    // A banner that was showing keeps its start and gets an end at the moment it is turned off, so
    // the Ops history shows when it ran. A cancelled schedule never ran and is left as it is.
    if (banner.isActive() && (banner.getEndsAt() == null || banner.getEndsAt().isAfter(now))) {
      banner.setEndsAt(now);
    }
    banner.setActive(false);
    banner.setScheduled(false);
    return toData(repository.save(banner));
  }

  /** Deletes a banner that is off. The active one must be turned off first. */
  @Transactional
  public void delete(Long id) {
    AppBannerEntity banner = find(id);
    if (banner.isActive()) {
      throw new BannerStateException("Turn this banner off before deleting it");
    }
    repository.delete(banner);
  }

  /**
   * How many users a banner with this version range and platform would reach, from what each user's
   * phone last reported.
   */
  @Transactional(readOnly = true)
  public BannerReachData reach(String minVersion, String maxVersion, BannerPlatform platform) {
    AppBannerEntity probe =
        AppBannerEntity.builder()
            .minVersion(blankToNull(minVersion))
            .maxVersion(blankToNull(maxVersion))
            .platform(platform == null ? BannerPlatform.ALL : platform)
            .build();
    AppVersionsResponse versions = metricsService.getAppVersions();
    long users =
        versions.getUsers().stream()
            .filter(u -> probe.getPlatform().includes(u.getPlatform()))
            .filter(u -> inVersionRange(probe, u.getAppVersion()))
            .count();
    return new BannerReachData(users, versions.getTotalUsers(), versions.getLatestVersion());
  }

  // ---------------------------------------------------------------------------

  /**
   * Keeps the banners up to date with the clock: an active banner whose end time has passed is
   * turned off (so Ops lists it as OFF, in history), then the waiting banner whose start time has
   * come takes over: the active banner is turned off and it turns active. A waiting banner already
   * past its end is just dropped. Done when a phone or Ops asks, and first in every Ops change
   * (turn on, turn off, edit), so a takeover that is already due never lands after an admin's
   * change. No background job is needed.
   */
  private void promoteDueBanner(Instant now) {
    repository
        .findFirstByActiveTrue()
        .filter(b -> b.getEndsAt() != null && !b.getEndsAt().isAfter(now))
        .ifPresent(
            b -> {
              b.setActive(false);
              repository.save(b);
            });
    repository
        .findFirstByScheduledTrue()
        .filter(b -> b.getStartsAt() == null || !b.getStartsAt().isAfter(now))
        .ifPresent(
            b -> {
              if (b.getEndsAt() != null && !b.getEndsAt().isAfter(now)) {
                b.setScheduled(false);
                repository.save(b);
                return;
              }
              repository.deactivateAllExcept(b.getId());
              b.setScheduled(false);
              b.setActive(true);
              repository.save(b);
            });
  }

  /**
   * True when an already-live banner is saved with the start it has (to the minute the form shows).
   */
  private static boolean isLiveBannersOwnStart(AppBannerEntity banner, Instant start) {
    Instant current = banner.getStartsAt();
    return banner.isActive()
        && current != null
        && (start.equals(current) || start.equals(current.truncatedTo(ChronoUnit.MINUTES)));
  }

  private AppBannerEntity find(Long id) {
    return repository.findById(id).orElseThrow(() -> new BannerNotFoundException(id));
  }

  private void apply(AppBannerEntity banner, AppBannerInput input) {
    String minVersion = blankToNull(input.minVersion());
    String maxVersion = blankToNull(input.maxVersion());
    if (minVersion != null
        && maxVersion != null
        && AppVersionUtil.compare(minVersion, maxVersion) >= 0) {
      throw new InvalidBannerException("min_version must be older than max_version");
    }
    // A start in the past would take over from the live banner without Ops noticing: reject it.
    // Leave starts_at empty for "start now". The form sends minutes, so this minute still counts as
    // now, and a live banner may keep the start it already has.
    Instant start = input.startsAt();
    if (start != null
        && start.isBefore(clock.instant().truncatedTo(ChronoUnit.MINUTES))
        && !isLiveBannersOwnStart(banner, start)) {
      throw new InvalidBannerException(
          "starts_at cannot be in the past; leave it empty to start now");
    }
    // A live banner is already showing, so a start in the future would hide it while Ops still sees
    // it as active. To show it later, turn it off and schedule it.
    if (start != null && banner.isActive() && start.isAfter(clock.instant())) {
      throw new InvalidBannerException(
          "A live banner can't be given a future starts_at; turn it off and schedule it instead");
    }
    // An active or waiting banner keeps its start time when the edit leaves starts_at empty, so
    // check ends_at against the start that will be saved, not only the one in the request.
    boolean keepsStart = input.startsAt() == null && (banner.isActive() || banner.isScheduled());
    Instant startsAt = keepsStart ? banner.getStartsAt() : input.startsAt();
    if (startsAt != null && input.endsAt() != null && !input.endsAt().isAfter(startsAt)) {
      throw new InvalidBannerException("ends_at must be after starts_at");
    }
    // The button opens the store page; its text is kept only when the button is on.
    boolean showUpdateButton = Boolean.TRUE.equals(input.showUpdateButton());
    String buttonLabel = showUpdateButton ? blankToNull(input.buttonLabel()) : null;
    banner.setKind(input.kind());
    banner.setTitle(input.title().trim());
    banner.setMessage(input.message().trim());
    banner.setShowUpdateButton(showUpdateButton);
    banner.setButtonLabel(buttonLabel);
    banner.setDismissible(input.dismissible() == null || input.dismissible());
    banner.setMinVersion(minVersion);
    banner.setMaxVersion(maxVersion);
    banner.setPlatform(input.platform() == null ? BannerPlatform.ALL : input.platform());
    banner.setStartsAt(startsAt);
    banner.setEndsAt(input.endsAt());
  }

  private AppBannerData toData(AppBannerEntity b) {
    return AppBannerData.from(b, clock.instant());
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
