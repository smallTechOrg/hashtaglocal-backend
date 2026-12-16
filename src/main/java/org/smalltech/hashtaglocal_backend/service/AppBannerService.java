package org.smalltech.hashtaglocal_backend.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.smalltech.hashtaglocal_backend.dto.AppVersionsResponse;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEntity;
import org.smalltech.hashtaglocal_backend.entity.AppBannerEventEntity;
import org.smalltech.hashtaglocal_backend.model.BannerEventType;
import org.smalltech.hashtaglocal_backend.model.BannerPlatform;
import org.smalltech.hashtaglocal_backend.model.BannerState;
import org.smalltech.hashtaglocal_backend.model.BannerStatus;
import org.smalltech.hashtaglocal_backend.model.request.AppBannerInput;
import org.smalltech.hashtaglocal_backend.model.response.ActiveBannerData;
import org.smalltech.hashtaglocal_backend.model.response.AppBannerData;
import org.smalltech.hashtaglocal_backend.model.response.BannerReachData;
import org.smalltech.hashtaglocal_backend.repository.AppBannerEventRepository;
import org.smalltech.hashtaglocal_backend.repository.AppBannerRepository;
import org.smalltech.hashtaglocal_backend.util.AppVersionUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * In-app banners ({@code app_banners}): which ones a phone should show, the Ops Dashboard's CRUD,
 * publish / turn off / order, reach estimates, and the seen / closed / tapped events.
 */
@Service
public class AppBannerService {

  private final AppBannerRepository repository;
  private final AppBannerEventRepository eventRepository;
  private final MetricsService metricsService;
  private final Clock clock;

  @Autowired
  public AppBannerService(
      AppBannerRepository repository,
      AppBannerEventRepository eventRepository,
      MetricsService metricsService) {
    this(repository, eventRepository, metricsService, Clock.systemUTC());
  }

  AppBannerService(
      AppBannerRepository repository,
      AppBannerEventRepository eventRepository,
      MetricsService metricsService,
      Clock clock) {
    this.repository = repository;
    this.eventRepository = eventRepository;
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
   * The banners a phone on {@code version} / {@code platform} should show now, the one to show
   * first first. A banner with a version range is not shown when the version is unknown.
   */
  @Transactional(readOnly = true)
  public List<ActiveBannerData> active(String version, String platform) {
    Instant now = clock.instant();
    String v = AppVersionUtil.sanitize(version);
    return repository.findAllByStatusOrderByDisplayOrderAscIdAsc(BannerStatus.PUBLISHED).stream()
        .filter(b -> b.stateAt(now) == BannerState.LIVE)
        .filter(b -> b.getPlatform().includes(platform))
        .filter(b -> inVersionRange(b, v))
        .map(ActiveBannerData::from)
        .toList();
  }

  /** Records what a phone did with a banner. {@code userId} is null when signed out. */
  @Transactional
  public void recordEvent(Long bannerId, BannerEventType event, Long userId) {
    if (!repository.existsById(bannerId)) {
      throw new BannerNotFoundException(bannerId);
    }
    eventRepository.save(
        AppBannerEventEntity.builder().bannerId(bannerId).userId(userId).event(event).build());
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

  /** Every banner, newest first, with its state now and its event counts. */
  @Transactional(readOnly = true)
  public List<AppBannerData> list() {
    Map<Long, Map<BannerEventType, Long>> counts = new HashMap<>();
    for (AppBannerEventRepository.BannerEventCount c : eventRepository.countByBannerAndEvent()) {
      counts
          .computeIfAbsent(c.getBannerId(), k -> new EnumMap<>(BannerEventType.class))
          .put(c.getEvent(), c.getTotal());
    }
    Instant now = clock.instant();
    return repository.findAllByOrderByIdDesc().stream()
        .map(b -> toData(b, now, counts.getOrDefault(b.getId(), Map.of())))
        .toList();
  }

  /** Saves a new banner as a draft. */
  @Transactional
  public AppBannerData create(AppBannerInput input, Long adminUserId) {
    AppBannerEntity banner = new AppBannerEntity();
    apply(banner, input);
    banner.setStatus(BannerStatus.DRAFT);
    banner.setCreatedByAdminId(adminUserId);
    return toData(repository.save(banner));
  }

  /** Edits a draft, scheduled or live banner. An ended one can't be edited: copy it instead. */
  @Transactional
  public AppBannerData update(Long id, AppBannerInput input) {
    AppBannerEntity banner = find(id);
    if (banner.stateAt(clock.instant()) == BannerState.ENDED) {
      throw new BannerStateException("This banner has ended and can't be edited");
    }
    apply(banner, input);
    return toData(repository.save(banner));
  }

  /**
   * Publishes a draft. With other banners live or scheduled, {@code showFirst} puts this one ahead
   * of all of them; otherwise it goes after them. An empty starts_at becomes now.
   */
  @Transactional
  public AppBannerData publish(Long id, boolean showFirst) {
    AppBannerEntity banner = find(id);
    if (banner.getStatus() != BannerStatus.DRAFT) {
      throw new BannerStateException("Only a draft can be published");
    }
    Instant now = clock.instant();
    if (banner.getStartsAt() == null) {
      banner.setStartsAt(now);
    }
    if (banner.getEndsAt() != null && !banner.getEndsAt().isAfter(now)) {
      throw new InvalidBannerException("ends_at has already passed");
    }
    List<AppBannerEntity> others =
        repository.findAllByStatusOrderByDisplayOrderAscIdAsc(BannerStatus.PUBLISHED).stream()
            .filter(b -> b.stateAt(now) != BannerState.ENDED)
            .toList();
    if (others.isEmpty()) {
      banner.setDisplayOrder(0);
    } else if (showFirst) {
      banner.setDisplayOrder(others.get(0).getDisplayOrder() - 1);
    } else {
      banner.setDisplayOrder(others.get(others.size() - 1).getDisplayOrder() + 1);
    }
    banner.setStatus(BannerStatus.PUBLISHED);
    return toData(repository.save(banner));
  }

  /** Turns a banner off: the app stops showing it at its next refresh. */
  @Transactional
  public AppBannerData end(Long id) {
    AppBannerEntity banner = find(id);
    if (banner.getStatus() != BannerStatus.PUBLISHED) {
      throw new BannerStateException("Only a published banner can be turned off");
    }
    banner.setStatus(BannerStatus.ENDED);
    return toData(repository.save(banner));
  }

  /** Deletes a draft. Published banners are turned off instead, so their history stays. */
  @Transactional
  public void delete(Long id) {
    AppBannerEntity banner = find(id);
    if (banner.getStatus() != BannerStatus.DRAFT) {
      throw new BannerStateException("Only a draft can be deleted; turn this one off instead");
    }
    repository.delete(banner);
  }

  /** Sets the order banners show in: the first id shows first. Ids not listed keep their order. */
  @Transactional
  public List<AppBannerData> reorder(List<Long> ids) {
    List<AppBannerEntity> banners = new ArrayList<>();
    for (Long id : ids) {
      banners.add(find(id));
    }
    for (int i = 0; i < banners.size(); i++) {
      banners.get(i).setDisplayOrder(i);
    }
    repository.saveAll(banners);
    return list();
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
    if (input.startsAt() != null
        && input.endsAt() != null
        && !input.endsAt().isAfter(input.startsAt())) {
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
    // A published banner keeps its start time when the edit leaves starts_at empty.
    if (input.startsAt() != null || banner.getStatus() != BannerStatus.PUBLISHED) {
      banner.setStartsAt(input.startsAt());
    }
    banner.setEndsAt(input.endsAt());
  }

  private AppBannerData toData(AppBannerEntity b) {
    return toData(b, clock.instant(), Map.of());
  }

  private static AppBannerData toData(
      AppBannerEntity b, Instant now, Map<BannerEventType, Long> counts) {
    return AppBannerData.from(
        b,
        now,
        counts.getOrDefault(BannerEventType.SEEN, 0L),
        counts.getOrDefault(BannerEventType.DISMISSED, 0L),
        counts.getOrDefault(BannerEventType.CLICKED, 0L));
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
