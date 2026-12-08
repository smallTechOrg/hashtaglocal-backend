package org.smalltech.hashtaglocal_backend.service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.EventApprovalEntity;
import org.smalltech.hashtaglocal_backend.entity.EventEntity;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.EventApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.EventPortalModel;
import org.smalltech.hashtaglocal_backend.model.EventTypeModel;
import org.smalltech.hashtaglocal_backend.repository.EventApprovalRepository;
import org.smalltech.hashtaglocal_backend.repository.EventRepository;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Models.EventData;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Models.Item;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Imports scraped events: the items of a scraper0 event source ({@link #importItems}).
 *
 * <p>Key behaviours:
 *
 * <ul>
 *   <li>Events with a blank {@code name} or no {@code startTime} are skipped. The image is
 *       optional: scraper0 returns the site's own image link (never a copy), and a signed link
 *       expires ({@code image_expires_at}), so the image is copied to GCS here, during the import.
 *       An item with no image, or whose image can't be copied, is saved without a picture (no
 *       default image) with a REJECTED approval row, so it never reaches the Ops review queue, and
 *       is counted in {@link ImportResult#withoutImage()}. Saving it keeps the {@code external_id}
 *       dedupe: the item comes back on every read, and is then skipped with no image download.
 *       Every other new event gets a PENDING approval row.
 *   <li>Deduplication: a scraper0 item whose id is already in {@code external_id} is skipped, and
 *       so is an event with the same {@code name} + {@code startTime} as an existing row.
 *   <li>Geocoding (address → lat/lng) is NOT performed here. The {@code location_id} field is left
 *       null; only the raw {@code address} string is saved. Run {@code POST /admin/events/geocode}
 *       afterwards.
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EventImportService {

  // Mirrors the one-time DB cleanup: UPDATE events SET link = regexp_replace(link,
  // '&utm_[^&]*=[^&]*', '', 'g') WHERE link LIKE '%utm_%'. Applied to every new link
  // before saving so freshly imported rows stay consistent with the cleaned-up ones.
  // '&utm_...' only ever matched non-first params in that cleanup; freshly scraped links can
  // have utm as the FIRST query param (e.g. "?utm_source=fb&id=1"), so the two patterns below
  // handle promoting the following '&' to '?' (or dropping the '?' entirely if utm was the only
  // param) before the shared '&utm_...' pattern strips the rest.
  private static final Pattern LEADING_UTM_PARAM_PATTERN = Pattern.compile("\\?utm_[^&]*=[^&]*&");
  private static final Pattern SOLE_LEADING_UTM_PARAM_PATTERN =
      Pattern.compile("\\?utm_[^&]*=[^&]*$");
  private static final Pattern UTM_PARAM_PATTERN = Pattern.compile("&utm_[^&]*=[^&]*");

  private final EventService eventService;
  private final EventRepository eventRepository;
  private final EventImageService eventImageService;
  private final EventApprovalRepository eventApprovalRepository;
  private final EventGeocodingService eventGeocodingService;

  /**
   * Outcome of one import: events saved, and how many of them were saved without a picture (no
   * image link, or one that could not be copied: an expired signed link, a download or upload
   * failure). Those are rejected automatically and are not in the Ops review queue.
   */
  public record ImportResult(int imported, int withoutImage) {
    public static final ImportResult NONE = new ImportResult(0, 0);
  }

  /** One event to import. */
  private record Candidate(
      String name,
      String organisation,
      EventPortalModel portal,
      EventTypeModel type,
      LocalDateTime startTime,
      LocalDateTime endTime,
      String address,
      String link,
      String image,
      String externalId,
      String sourceSiteId,
      Double latitude,
      Double longitude) {
    boolean hasCoordinates() {
      return validCoordinates(latitude, longitude);
    }
  }

  /**
   * Imports the items a scraper0 read returned for one event source. Insert only: an item whose
   * {@code id} is already in {@code events.external_id} is skipped (updates are left for later), as
   * is an older row with the same name and start time.
   *
   * <p>The portal is the enum value of the three original sites, otherwise {@link
   * EventPortalModel#WEB}; {@code source_site_id} keeps the site. The type is the item's {@code
   * category}, {@code OTHER} when it is not an {@link EventTypeModel}.
   *
   * @return the number of events saved, and how many of them have no picture
   */
  @Transactional
  public ImportResult importItems(String siteId, List<Item> items) {
    if (items == null || items.isEmpty()) {
      return ImportResult.NONE;
    }
    EventPortalModel portal = EventPortalModel.fromSiteId(siteId);
    Set<String> seenIds = new HashSet<>();
    List<Candidate> candidates = new ArrayList<>();
    for (Item item : items) {
      EventData d = item.data();
      if (d == null || item.id() == null || item.id().isBlank()) {
        log.debug("Skipping scraper0 item without id or data from {}", siteId);
        continue;
      }
      if (!seenIds.add(item.id())) {
        continue;
      }
      LocalDateTime start = parseTime(d.startTime());
      if (!hasRequiredFields(d.name(), start)) {
        continue;
      }
      String link = firstNonBlank(d.link(), d.sourceUrl());
      if (link == null) {
        log.debug("Skipping event '{}' — no link", d.name());
        continue;
      }
      // An event needs a place: an address, the coordinates the site published, or "online".
      // Placeholders ("To be conveyed", "TBA", "address") count as no address.
      String address = d.address() == null ? null : d.address().strip();
      boolean coordinates = validCoordinates(d.latitude(), d.longitude());
      if (EventAddresses.isMissing(address)) {
        if (Boolean.TRUE.equals(d.isOnline()) || EventAddresses.saysOnline(address)) {
          address = EventAddresses.ONLINE;
        } else if (coordinates) {
          address = EventAddresses.NOT_GIVEN;
        } else {
          log.debug("Skipping event '{}' — no address ('{}')", d.name(), address);
          continue;
        }
      }
      if (eventRepository.existsByExternalId(item.id())) {
        log.debug("Skipping already imported item {} ('{}')", item.id(), d.name());
        continue;
      }
      candidates.add(
          new Candidate(
              d.name(),
              d.organisation(),
              portal,
              parseEventType(d.category()),
              start,
              parseTime(d.endTime()),
              address,
              link,
              d.image(),
              item.id(),
              siteId,
              d.latitude(),
              d.longitude()));
    }
    return saveNew(candidates, items.size());
  }

  /** A real point: both present, in range, and not the 0,0 a missing value often becomes. */
  static boolean validCoordinates(Double lat, Double lng) {
    return lat != null
        && lng != null
        && Math.abs(lat) <= 90
        && Math.abs(lng) <= 180
        && !(lat == 0 && lng == 0);
  }

  private boolean hasRequiredFields(String name, LocalDateTime startTime) {
    if (name == null || name.isBlank()) {
      log.debug("Skipping event with blank name");
      return false;
    }
    if (startTime == null) {
      log.debug("Skipping event '{}' — startTime is null", name);
      return false;
    }
    return true;
  }

  /**
   * The name + start time dedupe against older rows, the image copy to GCS, one bulk save, and a
   * PENDING approval row per saved event.
   */
  private ImportResult saveNew(List<Candidate> candidates, int received) {
    List<EventEntity> toSave = new ArrayList<>();
    List<Candidate> saving = new ArrayList<>();
    int withoutImage = 0;

    for (Candidate c : candidates) {
      try {
        if (eventRepository.existsByNameAndStartTime(c.name(), c.startTime())) {
          log.debug("Skipping duplicate event '{}' at {}", c.name(), c.startTime());
          continue;
        }

        // Download the image from the site's link, upload to GCS, and persist a MediaEntity row.
        // No image, or one that can't be stored: saved without a picture, and rejected below.
        MediaEntity media = c.image() == null || c.image().isBlank() ? null : copyImage(c);
        if (media == null) {
          withoutImage++;
        }

        toSave.add(toEntity(c, media));
        saving.add(c);
      } catch (Exception e) {
        log.warn("Skipping event '{}' due to error: {}", c.name(), e.getMessage());
      }
    }

    List<EventEntity> saved = eventService.saveAll(toSave);

    // Where the site published coordinates, pin the event there: exact, and no address lookup.
    // Anything that fails here is left for the address geocoding pass.
    for (int i = 0; i < saved.size() && i < saving.size(); i++) {
      Candidate c = saving.get(i);
      if (c.hasCoordinates()) {
        eventGeocodingService.locateAt(saved.get(i), c.latitude(), c.longitude());
      }
    }

    // A PENDING approval row for every newly imported event with a picture, so it lands in the
    // admin review queue before appearing on the public site. One without a picture is REJECTED
    // straight away: it is never shown publicly, so it is kept out of the queue.
    LocalDateTime rejectedAt = LocalDateTime.now();
    List<EventApprovalEntity> approvals =
        saved.stream()
            .map(
                e ->
                    e.getMedia() != null
                        ? EventApprovalEntity.builder()
                            .eventId(e.getId())
                            .status(EventApprovalStatus.PENDING)
                            .build()
                        : EventApprovalEntity.builder()
                            .eventId(e.getId())
                            .status(EventApprovalStatus.REJECTED)
                            .reviewedAt(rejectedAt)
                            .build())
            .toList();
    eventApprovalRepository.saveAll(approvals);

    log.info(
        "Imported {} new events ({} received, {} skipped, {} rejected without a picture)",
        toSave.size(),
        received,
        received - toSave.size(),
        withoutImage);
    return new ImportResult(toSave.size(), withoutImage);
  }

  /** The stored image, or null (logged) when it could not be downloaded or uploaded. */
  private MediaEntity copyImage(Candidate c) {
    MediaEntity media = null;
    String reason = "download or upload failed";
    try {
      media = eventImageService.downloadAndStore(c.image());
    } catch (Exception e) {
      reason = e.getClass().getSimpleName() + ": " + e.getMessage();
    }
    if (media == null) {
      log.warn(
          "Rejecting event '{}' ({}): no picture — image could not be copied: {}",
          c.name(),
          c.externalId(),
          reason);
    }
    return media;
  }

  private EventEntity toEntity(Candidate c, MediaEntity media) {
    return EventEntity.builder()
        .name(c.name())
        .organisation(c.organisation())
        .portal(c.portal())
        .type(c.type())
        .startTime(c.startTime())
        .endTime(c.endTime())
        .address(c.address())
        .link(stripUtmParams(c.link()))
        .media(media)
        .externalId(c.externalId())
        .sourceSiteId(c.sourceSiteId())
        .build();
  }

  /**
   * scraper0 times are ISO-8601 UTC ({@code 2026-03-14T04:30:00.000Z}). They are stored as UTC
   * wall-clock {@link LocalDateTime}, as the legacy import did (Jackson reads a {@code Z} time as
   * UTC), so the name + start time dedupe matches older rows.
   */
  static LocalDateTime parseTime(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String s = raw.trim();
    try {
      return OffsetDateTime.parse(s).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    } catch (DateTimeParseException ignored) {
      // No offset: take it as UTC already.
    }
    try {
      return LocalDateTime.parse(s);
    } catch (DateTimeParseException e) {
      log.debug("Unparseable time '{}'", raw);
      return null;
    }
  }

  private static String firstNonBlank(String a, String b) {
    if (a != null && !a.isBlank()) {
      return a;
    }
    return b != null && !b.isBlank() ? b : null;
  }

  private String stripUtmParams(String link) {
    if (link == null || link.isBlank()) {
      return link;
    }
    String result = LEADING_UTM_PARAM_PATTERN.matcher(link).replaceFirst("?");
    result = SOLE_LEADING_UTM_PARAM_PATTERN.matcher(result).replaceFirst("");
    return UTM_PARAM_PATTERN.matcher(result).replaceAll("");
  }

  /**
   * Converts a type string from the scrape response into an {@link EventTypeModel} enum value.
   *
   * <p>The input is expected to match the enum name exactly (e.g. {@code "BEACH_CLEANUP"}, {@code
   * "TREKANDPLOG"}). Unrecognised strings fall back to {@link EventTypeModel#OTHER}.
   */
  private EventTypeModel parseEventType(String raw) {
    if (raw == null || raw.isBlank()) {
      return EventTypeModel.OTHER;
    }
    try {
      return EventTypeModel.valueOf(raw.trim().toUpperCase(Locale.ENGLISH));
    } catch (IllegalArgumentException e) {
      log.warn("Unknown event type '{}', defaulting to OTHER", raw);
      return EventTypeModel.OTHER;
    }
  }
}
