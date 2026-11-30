package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
}
