package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.response.EventData;
import org.smalltech.hashtaglocal_backend.model.response.EventListResponseData;
import org.smalltech.hashtaglocal_backend.service.EventService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Event", description = "Event APIs")
@RequiredArgsConstructor
public class EventController {

  private final EventService eventService;

  @GetMapping("/api/v1/events")
  @Operation(
      summary = "List live events",
      description =
          "Returns approved, active events that are not over yet (end time, or start time when"
              + " there is no end time, is now or later), soonest first. Only events with a"
              + " resolved location and an image are listed. Optional hashtag: only events in"
              + " that locality or one inside it; blank or 'india' for all localities.")
  public NewAPIResponse<EventListResponseData> getEvents(
      @Parameter(description = "Locality hashtag, with or without '#', e.g. bengaluru")
          @RequestParam(required = false)
          String hashtag) {
    List<EventData> events = eventService.getLiveEventData(hashtag);
    return NewAPIResponse.<EventListResponseData>builder()
        .data(EventListResponseData.builder().events(events).build())
        .build();
  }
}
