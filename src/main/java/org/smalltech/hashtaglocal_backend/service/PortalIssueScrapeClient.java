package org.smalltech.hashtaglocal_backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.dto.TrackIssueScrapeResponseDTO;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Client;
import org.springframework.stereotype.Service;

/**
 * Looks up a BBMP complaint through scraper0: {@code POST
 * /v2/sites/smartoneblr-com/actions/track_issue/read} with {@code {"input": {"tracking_id"}}}. No
 * portal login: the complaint status page is public.
 */
@Service
@Slf4j
public class PortalIssueScrapeClient {

  static final String SITE_ID = "smartoneblr-com";
  static final String TRACK_ACTION = "track_issue";
  static final int TRACK_TIMEOUT_S = 120;

  private final Scraper0Client scraper0Client;
  private final ObjectMapper objectMapper;

  public PortalIssueScrapeClient(Scraper0Client scraper0Client, ObjectMapper objectMapper) {
    this.scraper0Client = scraper0Client;
    this.objectMapper = objectMapper;
  }

  public boolean isConfigured() {
    return scraper0Client.isConfigured();
  }

  /**
   * @param portal the stored portal ({@code SMARTONEBLR}); scraper0 has one BBMP site
   * @throws org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Exception when scraper0
   *     fails or the lookup is still running
   */
  public TrackIssueScrapeResponseDTO trackIssue(String portal, String trackingId) {
    if (trackingId == null) {
      throw new IllegalArgumentException("trackingId must not be null for portal: " + portal);
    }

    log.debug("Tracking portal issue portal={} trackingId={}", portal, trackingId);
    JsonNode output =
        scraper0Client.lookup(
            SITE_ID, TRACK_ACTION, Map.of("tracking_id", trackingId), null, TRACK_TIMEOUT_S);

    JsonNode metaData = output.get("meta_data");
    @SuppressWarnings("unchecked")
    Map<String, Object> meta =
        metaData == null || !metaData.isObject()
            ? null
            : objectMapper.convertValue(metaData, Map.class);
    return TrackIssueScrapeResponseDTO.builder()
        .data(
            TrackIssueScrapeResponseDTO.Data.builder()
                .status(output.path("status").asText(null))
                .metaData(meta)
                .build())
        .build();
  }
}
