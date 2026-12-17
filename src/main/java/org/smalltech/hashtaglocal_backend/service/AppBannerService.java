package org.smalltech.hashtaglocal_backend.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.dto.AppVersionsResponse;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.BannerState;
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
 * turn on / turn off (one banner active at a time), reach estimates, and the seen / closed / tapped
 * events.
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
  @Transactional(readOnly = true)
  public Optional<ActiveBannerData> active(String version, String platform) {
    Instant now = clock.instant();
    String v = AppVersionUtil.sanitize(version);
    return repository
        .findFirstByActiveTrue()
        .filter(b -> b.stateAt(now) == BannerState.LIVE)
        .filter(b -> b.getPlatform().includes(platform))
        .filter(b -> inVersionRange(b, v))
        .map(ActiveBannerData::from);
  }

  /**
   * Adds one to the active banner's seen, closed or tapped count. An event for a banner that is off
   * is not counted (the phone gets the same 204); an unknown id is not found.
   */
  @Transactional
  public void recordEvent(Long bannerId, BannerEventType event) {
    int updated =
        switch (event) {
          case SEEN -> repository.incrementSeen(bannerId);
          case DISMISSED -> repository.incrementDismissed(bannerId);
          case CLICKED -> repository.incrementClicked(bannerId);
        };
    if (updated == 0 && !repository.existsById(bannerId)) {
      throw new BannerNotFoundException(bannerId);
    }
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

  /** Every banner, newest first, with its state now and its seen / closed / tapped counts. */
  @Transactional(readOnly = true)
  public List<AppBannerData> list() {
    Instant now = clock.instant();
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
    banner.setCreatedByAdminId(adminUserId);
    return toData(repository.save(banner));
  }

  /** Edits a banner, on or off. An active banner's change reaches phones at their next refresh. */
  @Transactional
  public AppBannerData update(Long id, AppBannerInput input) {
    AppBannerEntity banner = find(id);
    apply(banner, input);
    return toData(repository.save(banner));
  }

  /**
   * Makes this the one active banner: the banner active before it, if any, is turned off in the
   * same transaction. An empty starts_at becomes now.
   */
  @Transactional
  public AppBannerData activate(Long id) {
    AppBannerEntity banner = find(id);
    Instant now = clock.instant();
    if (banner.getEndsAt() != null && !banner.getEndsAt().isAfter(now)) {
      throw new InvalidBannerException("ends_at has already passed; change it first");
    }
    repository.deactivateAllExcept(id);
    if (banner.getStartsAt() == null) {
      banner.setStartsAt(now);
    }
    banner.setActive(true);
    return toData(repository.save(banner));
  }

  /** Turns a banner off: the app stops showing it at its next refresh. */
  @Transactional
  public AppBannerData deactivate(Long id) {
    AppBannerEntity banner = find(id);
    banner.setActive(false);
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
    // An active banner keeps its start time when the edit leaves starts_at empty, so check ends_at
    // against the start that will be saved, not only the one in the request.
    boolean keepsStart = input.startsAt() == null && banner.isActive();
    Instant startsAt = keepsStart ? banner.getStartsAt() : input.startsAt();
    if (startsAt != null && input.endsAt() != null && !input.endsAt().isAfter(startsAt)) {
      throw new InvalidBannerException("ends_at must be after starts_at");
    }
    String buttonLabel = blankToNull(input.buttonLabel());
    String buttonUrl = blankToNull(input.buttonUrl());
    if (buttonUrl != null && buttonLabel == null) {
      throw new InvalidBannerException("button_label is required when button_url is set");
    }
    banner.setKind(input.kind());
    banner.setTitle(input.title().trim());
    banner.setMessage(input.message().trim());
    banner.setButtonLabel(buttonLabel);
    banner.setButtonUrl(buttonUrl);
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
