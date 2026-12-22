package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.smalltech.hashtaglocal_backend.entity.EventApprovalEntity;
import org.smalltech.hashtaglocal_backend.entity.EventEntity;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.EventApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.response.EventData;
import org.smalltech.hashtaglocal_backend.repository.EventApprovalRepository;
import org.smalltech.hashtaglocal_backend.repository.EventRepository;

/** GET /api/v1/events lists only active, geocoded events that have a picture. */
class EventServicePublicListingTest {

  private final EventRepository events = mock(EventRepository.class);
  private final EventApprovalRepository approvals = mock(EventApprovalRepository.class);
  private final GCSService gcs = mock(GCSService.class);
  private final EventService service = new EventService(events, approvals, gcs);

  private static Location location() {
    Location l = new Location();
    l.setPoint(new GeometryFactory().createPoint(new Coordinate(77.6, 12.9)));
    return l;
  }

  private static EventEntity event(long id, boolean withImage, boolean geocoded) {
    EventEntity e = new EventEntity();
    e.setId(id);
    e.setName("Event " + id);
    e.setActive(true);
    e.setLocation(geocoded ? location() : null);
    e.setMedia(withImage ? MediaEntity.builder().url("events/" + id + ".jpg").build() : null);
    return e;
  }

  @Test
  void eventsWithoutAnImageAreNeverListed() {
    when(approvals.findByStatus(EventApprovalStatus.APPROVED))
        .thenReturn(
            List.of(1L, 2L, 3L).stream()
                .map(
                    id ->
                        EventApprovalEntity.builder()
                            .eventId(id)
                            .status(EventApprovalStatus.APPROVED)
                            .build())
                .toList());
    when(events.findAllById(anyIterable()))
        .thenReturn(List.of(event(1, true, true), event(2, false, true), event(3, true, false)));
    when(gcs.generateSignedUrl(anyString())).thenReturn("https://signed/img.jpg");

    List<EventData> listed = service.getAllAsEventData();

    assertThat(listed).extracting(EventData::getId).containsExactly(1L);
    assertThat(listed.get(0).getImageUrl()).isEqualTo("https://signed/img.jpg");
  }

  @Test
  void eventsAreListedSoonestFirst() {
    when(approvals.findByStatus(EventApprovalStatus.APPROVED))
        .thenReturn(
            List.of(1L, 2L, 3L, 4L, 5L).stream()
                .map(
                    id ->
                        EventApprovalEntity.builder()
                            .eventId(id)
                            .status(EventApprovalStatus.APPROVED)
                            .build())
                .toList());
    LocalDateTime dec23 = LocalDateTime.of(2026, 12, 23, 16, 0);
    // In the jumbled order the live API returned (31 Jan before 28 Dec, and so on).
    when(events.findAllById(anyIterable()))
        .thenReturn(
            List.of(
                startingAt(event(1, true, true), dec23.plusDays(39)), // 31 Jan
                startingAt(event(2, true, true), null), // no start time
                startingAt(event(3, true, true), dec23.plusDays(5)), // 28 Dec
                startingAt(event(4, true, true), dec23), // 23 Dec, 16:00
                startingAt(event(5, true, true), dec23.minusHours(3)))); // 23 Dec, 13:00
    when(gcs.generateSignedUrl(anyString())).thenReturn("https://signed/img.jpg");

    List<EventData> listed = service.getAllAsEventData();

    assertThat(listed).extracting(EventData::getId).containsExactly(5L, 4L, 3L, 1L, 2L);
  }

  private static EventEntity startingAt(EventEntity e, LocalDateTime start) {
    e.setStartTime(start);
    return e;
  }
}
