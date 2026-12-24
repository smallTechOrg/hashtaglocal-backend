package org.smalltech.hashtaglocal_backend.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.EventApprovalEntity;
import org.smalltech.hashtaglocal_backend.entity.EventEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.EventApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.EventPortalModel;
import org.smalltech.hashtaglocal_backend.model.response.EventData;
import org.smalltech.hashtaglocal_backend.repository.EventApprovalRepository;
import org.smalltech.hashtaglocal_backend.repository.EventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service layer for event read and write operations.
 *
 * <p>Acts as the single point of access to {@link EventRepository} for the rest of the application.
 * Controllers and import services call this instead of the repository directly, keeping database
 * logic in one place.
 */
@Service
@RequiredArgsConstructor
public class EventService {

  private final EventRepository eventRepository;
  private final EventApprovalRepository eventApprovalRepository;
  private final GCSService gcsService;

  /**
   * Returns all events in the database.
   *
   * <p>Read-only transaction — no locking overhead for a simple SELECT.
   */
  @Transactional(readOnly = true)
  public List<EventEntity> getAll() {
    return eventRepository.findAll();
  }

  /** Persists a single event and returns the saved entity (with generated id). */
  @Transactional
  public EventEntity save(EventEntity event) {
    return eventRepository.save(event);
  }

  /**
   * Persists a batch of events in a single transaction.
   *
   * <p>Used by {@link EventImportService} to bulk-insert all rows from a CSV file at once, reducing
   * the number of round-trips to the database.
   */
  @Transactional
  public List<EventEntity> saveAll(List<EventEntity> events) {
    return eventRepository.saveAll(events);
  }

  /**
   * The public event list: live {@code APPROVED} events, soonest first, mapped to {@link
   * EventData}.
   *
   * <p>Live means not over yet: the end time is now or later, or, for an event with no end time,
   * the start time is. So events happening right now are included, and events with neither time are
   * not. Times are stored in UTC.
   *
   * <p>Events that are still {@code PENDING} or have been {@code REJECTED} are excluded, as are
   * events without a linked {@link Location} (geocoding still pending) or a picture. The
   * admin-provided {@code displayName} is used as the event name when set.
   *
   * @param hashtag only events in this locality or one inside it (with or without '#', any case);
   *     blank or {@code india} (the root) for all localities
   */
  @Transactional(readOnly = true)
  public List<EventData> getLiveEventData(String hashtag) {
    return getLiveEventData(hashtag, LocalDateTime.now(ZoneOffset.UTC));
  }

  List<EventData> getLiveEventData(String hashtag, LocalDateTime nowUtc) {
    List<EventApprovalEntity> approvals =
        eventApprovalRepository.findByStatus(EventApprovalStatus.APPROVED);
    if (approvals.isEmpty()) return List.of();

    Map<Long, EventApprovalEntity> approvalMap =
        approvals.stream().collect(Collectors.toMap(EventApprovalEntity::getEventId, a -> a));
    String wantedTag = normaliseHashtag(hashtag);
    boolean allLocalities = wantedTag.isEmpty() || ROOT_HASHTAG.equals(wantedTag);

    return eventRepository.findAllById(approvalMap.keySet()).stream()
        // Shown publicly only when active, geocoded and with a picture. Events imported without an
        // image are rejected at import (older ones may still wait in the Ops review with a "No
        // image" flag) and are never listed here.
        .filter(e -> e.isActive() && e.getLocation() != null && e.getMedia() != null)
        .filter(e -> isLive(e, nowUtc))
        .filter(e -> allLocalities || isInLocality(e, wantedTag))
        // Soonest first. The database returns rows in no particular order, which put later events
        // above sooner ones in the app. Events without a start time go last; id breaks ties.
        .sorted(
            Comparator.comparing(
                    EventEntity::getStartTime, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(EventEntity::getId, Comparator.nullsLast(Comparator.naturalOrder())))
        .map(
            e -> {
              EventApprovalEntity approval = approvalMap.get(e.getId());
              EventData base = toEventData(e);
              // Apply admin display name override when set
              if (approval != null
                  && approval.getDisplayName() != null
                  && !approval.getDisplayName().isBlank()) {
                return base.toBuilder().name(approval.getDisplayName()).build();
              }
              return base;
            })
        .toList();
  }

  private static final String ROOT_HASHTAG = "india";

  /** Not over yet: ends now or later, or (no end time) starts now or later. */
  static boolean isLive(EventEntity event, LocalDateTime nowUtc) {
    LocalDateTime end = event.getEndTime() != null ? event.getEndTime() : event.getStartTime();
    return end != null && !end.isBefore(nowUtc);
  }

  /** The event's locality, or any locality it sits inside, has this hashtag. */
  private static boolean isInLocality(EventEntity event, String wantedTag) {
    Locality locality = event.getLocation().getLocality();
    return locality != null
        && hashtagsWithAncestors(locality).stream()
            .anyMatch(tag -> normaliseHashtag(tag).equals(wantedTag));
  }

  /** "#Bengaluru", "bengaluru " and "BENGALURU" all become "bengaluru". */
  private static String normaliseHashtag(String hashtag) {
    return hashtag == null ? "" : hashtag.trim().replaceFirst("^#", "").toLowerCase(Locale.ROOT);
  }

  /**
   * Loads a batch of events by their IDs. Used by admin controllers to look up events after
   * fetching approval rows.
   */
  @Transactional(readOnly = true)
  public List<EventEntity> findByIds(Collection<Long> ids) {
    return eventRepository.findAllById(ids);
  }

  /**
   * The portal to show: the named portals as before, and for {@link EventPortalModel#WEB} (any
   * scraper0 site added in Ops) the site itself, e.g. "karmana-in", not the generic "WEB".
   */
  static String portalName(EventEntity entity) {
    EventPortalModel portal = entity.getPortal();
    if (portal == EventPortalModel.WEB
        && entity.getSourceSiteId() != null
        && !entity.getSourceSiteId().isBlank()) {
      return entity.getSourceSiteId();
    }
    return portal != null ? portal.name() : null;
  }

  /**
   * Converts a database {@link EventEntity} into the API response model {@link EventData}.
   *
   * <p>Extracts lat/lng from the PostGIS Point stored in the linked {@link Location}. If no
   * Location has been linked yet (geocoding pending), the {@code location} field in the response is
   * left null.
   */
  public EventData toEventData(EventEntity entity) {
    Location loc = entity.getLocation();
    EventData.LocationData locationData = null;
    if (loc != null) {
      Locality locality = loc.getLocality();
      EventData.LocalityData localityData =
          locality != null
              ? EventData.LocalityData.builder().hashtags(hashtagsWithAncestors(locality)).build()
              : null;
      locationData =
          EventData.LocationData.builder()
              .lat(loc.getPoint().getY())
              .lng(loc.getPoint().getX())
              .name(loc.getName())
              .locality(localityData)
              .build();
    }

    // Generate a fresh signed URL each time — GCS paths in DB never expire, but signed URLs do.
    MediaEntity media = entity.getMedia();
    String imageUrl = media != null ? gcsService.generateSignedUrl(media.getUrl()) : null;

    return EventData.builder()
        .id(entity.getId())
        .name(entity.getName())
        .organisation(entity.getOrganisation())
        .imageUrl(imageUrl)
        .portal(portalName(entity))
        .type(entity.getType() != null ? entity.getType().name() : null)
        .startTime(entity.getStartTime())
        .endTime(entity.getEndTime())
        .location(locationData)
        .address(entity.getAddress())
        .link(entity.getLink())
        .metaData(entity.getMetaData())
        .build();
  }

  /**
   * Builds an {@link EventData} for the admin ops portal, adding approval metadata.
   *
   * <p>Unlike the public {@link #toEventData(EventEntity)}, this version:
   *
   * <ul>
   *   <li>Always uses the original scraped name so admins see what was ingested.
   *   <li>Populates {@code approvalStatus} with the current decision.
   *   <li>Populates {@code displayName} with any admin override already saved.
   * </ul>
   */
  public EventData toAdminEventData(EventEntity entity, EventApprovalEntity approval) {
    EventData base = toEventData(entity);
    return base.toBuilder()
        .approvalStatus(
            approval != null ? approval.getStatus().name() : EventApprovalStatus.PENDING.name())
        .displayName(approval != null ? approval.getDisplayName() : null)
        .createdAt(entity.getCreatedAt())
        .build();
  }

  /**
   * The locality's own hashtag first, then each ancestor's (e.g. {@code #bijnor}, {@code #india}),
   * so a parent channel such as {@code #india} matches the events of all its localities. The own
   * hashtag stays first because clients display {@code hashtags[0]}.
   */
  static List<String> hashtagsWithAncestors(Locality locality) {
    List<String> tags = new ArrayList<>();
    Set<Long> seen = new HashSet<>();
    for (Locality l = locality; l != null && tags.size() < 10; l = l.getParent()) {
      if (l.getId() != null && !seen.add(l.getId())) {
        break; // defensive: a cycle in parent_id must not loop forever
      }
      if (l.getHashtag() != null && !tags.contains(l.getHashtag())) {
        tags.add(l.getHashtag());
      }
    }
    return tags;
  }
}
