package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.smalltech.hashtaglocal_backend.entity.EventApprovalEntity;
import org.smalltech.hashtaglocal_backend.entity.EventEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.EventApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.response.EventData;
import org.smalltech.hashtaglocal_backend.repository.EventApprovalRepository;
import org.smalltech.hashtaglocal_backend.repository.EventRepository;

/**
 * GET /api/v1/events lists live, active, geocoded events that have a picture, soonest first,
 * optionally only for one locality.
 */
class EventServicePublicListingTest {

  /** "Now" for every test, in UTC like the stored event times. */
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 23, 10, 0);

  private final EventRepository events = mock(EventRepository.class);
  private final EventApprovalRepository approvals = mock(EventApprovalRepository.class);
  private final GCSService gcs = mock(GCSService.class);
  private final EventService service = new EventService(events, approvals, gcs);

  private static final Locality INDIA = locality(1, "#india", null);
  private static final Locality BENGALURU = locality(2, "#bengaluru", INDIA);
  private static final Locality KORAMANGALA = locality(3, "#koramangala", BENGALURU);
  private static final Locality MUMBAI = locality(4, "#mumbai", INDIA);

  @BeforeEach
  void signedImages() {
    when(gcs.generateSignedUrl(anyString())).thenReturn("https://signed/img.jpg");
  }

  private static Locality locality(long id, String hashtag, Locality parent) {
    Locality l = new Locality();
    l.setId(id);
    l.setHashtag(hashtag);
    l.setParent(parent);
    return l;
  }

  private static Location location(Locality locality) {
    Location l = new Location();
    l.setPoint(new GeometryFactory().createPoint(new Coordinate(77.6, 12.9)));
    l.setLocality(locality);
    return l;
  }

  /** An active, geocoded event with a picture, starting tomorrow, in Koramangala. */
  private static EventEntity event(long id) {
    EventEntity e = new EventEntity();
    e.setId(id);
    e.setName("Event " + id);
    e.setActive(true);
    e.setLocation(location(KORAMANGALA));
    e.setMedia(MediaEntity.builder().url("events/" + id + ".jpg").build());
    e.setStartTime(NOW.plusDays(1));
    return e;
  }

  private static EventEntity timed(EventEntity e, LocalDateTime start, LocalDateTime end) {
    e.setStartTime(start);
    e.setEndTime(end);
    return e;
  }

  private void approvedEvents(EventEntity... list) {
    when(approvals.findByStatus(EventApprovalStatus.APPROVED))
        .thenReturn(
            java.util.Arrays.stream(list)
                .map(
                    e ->
                        EventApprovalEntity.builder()
                            .eventId(e.getId())
                            .status(EventApprovalStatus.APPROVED)
                            .build())
                .toList());
    when(events.findAllById(anyIterable())).thenReturn(List.of(list));
  }

  private List<Long> listedIds(String hashtag) {
    return service.getLiveEventData(hashtag, NOW).stream().map(EventData::getId).toList();
  }

  @Test
  void eventsWithoutAnImageOrLocationAreNeverListed() {
    EventEntity noImage = event(2);
    noImage.setMedia(null);
    EventEntity notGeocoded = event(3);
    notGeocoded.setLocation(null);
    approvedEvents(event(1), noImage, notGeocoded);

    List<EventData> listed = service.getLiveEventData(null, NOW);

    assertThat(listed).extracting(EventData::getId).containsExactly(1L);
    assertThat(listed.get(0).getImageUrl()).isEqualTo("https://signed/img.jpg");
  }

  @Test
  void eventsAreListedSoonestFirst() {
    // In the jumbled order the live API returned (31 Jan before 28 Dec, and so on).
    approvedEvents(
        timed(event(1), NOW.plusDays(39), null), // 31 Jan
        timed(event(3), NOW.plusDays(5), null), // 28 Dec
        timed(event(4), NOW.plusHours(6), null), // today, 16:00
        timed(event(5), NOW.plusHours(3), null)); // today, 13:00

    assertThat(listedIds(null)).containsExactly(5L, 4L, 3L, 1L);
  }

  @Test
  void onlyEventsThatAreNotOverAreListed() {
    approvedEvents(
        timed(event(1), NOW.minusDays(2), NOW.minusDays(1)), // ended yesterday
        timed(event(2), NOW.minusHours(2), NOW.plusHours(2)), // happening now
        timed(event(3), NOW.minusHours(1), null), // started, no end time: over
        timed(event(4), NOW.plusDays(1), null), // tomorrow, no end time
        timed(event(5), NOW.minusHours(1), NOW), // ends this very minute
        timed(event(6), null, null)); // no times at all

    assertThat(listedIds(null)).containsExactly(2L, 5L, 4L);
  }

  @Test
  void hashtagListsEventsInThatLocalityOrInsideIt() {
    EventEntity inMumbai = event(2);
    inMumbai.setLocation(location(MUMBAI));
    approvedEvents(event(1), inMumbai); // event 1 is in Koramangala, inside Bengaluru

    assertThat(listedIds("bengaluru")).containsExactly(1L);
    assertThat(listedIds("#Koramangala ")).containsExactly(1L);
    assertThat(listedIds("MUMBAI")).containsExactly(2L);
    assertThat(listedIds("delhi")).isEmpty();
  }

  @Test
  void blankOrIndiaHashtagListsAllLocalities() {
    EventEntity inMumbai = event(2);
    inMumbai.setLocation(location(MUMBAI));
    approvedEvents(event(1), inMumbai);

    assertThat(listedIds(null)).containsExactlyInAnyOrder(1L, 2L);
    assertThat(listedIds("  ")).containsExactlyInAnyOrder(1L, 2L);
    assertThat(listedIds("#india")).containsExactlyInAnyOrder(1L, 2L);
  }
}
