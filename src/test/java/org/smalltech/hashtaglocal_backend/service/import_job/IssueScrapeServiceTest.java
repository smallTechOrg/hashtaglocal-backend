package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.smalltech.hashtaglocal_backend.service.GoogleMapsGeocodingService;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Client;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Exception;

/**
 * Part 2: the daily scrape looks up new BBMP complaints with track_issue and saves them as a dump.
 */
class IssueScrapeServiceTest {

  private final ObjectMapper json = new ObjectMapper();
  private final Scraper0Client scraper0 = mock(Scraper0Client.class);
  private final DataDumpService dumps = mock(DataDumpService.class);
  private final DataDumpRepository dumpRepository = mock(DataDumpRepository.class);
  private final GCSService gcs = mock(GCSService.class);
  private final GoogleMapsGeocodingService geocoder = mock(GoogleMapsGeocodingService.class);

  private IssueScrapeService service(Long startNumber, int maxLookups, int stopAfterMissing) {
    return new IssueScrapeService(
        scraper0,
        dumps,
        dumpRepository,
        gcs,
        geocoder,
        json,
        startNumber,
        maxLookups,
        stopAfterMissing,
        25);
  }

  private JsonNode found(String status, String address) throws Exception {
    return json.readTree(
        """
        {"status": "%s",
         "applicant_details": {"tracking_id": "x", "category": "Road Maintenance(Engg)",
           "sub_category": "Potholes", "created_at": "21/12/2026 12:11", "ward": "Jakkur/17",
           "address": %s, "description": "Big pothole", "image_url": "https://s3.example/p.jpg"},
         "meta_data": {"staff_name": "Someone", "mobile_number": "9999999999"}}
        """
            .formatted(status, address == null ? "null" : "\"" + address + "\""));
  }

  private static Scraper0Exception notFound() {
    return new Scraper0Exception(
        422, Scraper0Exception.ACTION_FAILED, "Complaint details not found. Invalid ID?");
  }

  private void lookup(String number, JsonNode output) {
    when(scraper0.lookup(
            eq("smartoneblr-com"),
            eq("track_issue"),
            eq(Map.of("tracking_id", number)),
            isNull(),
            anyInt()))
        .thenReturn(output);
  }

  private void lookupFails(String number, Scraper0Exception e) {
    when(scraper0.lookup(any(), any(), eq(Map.of("tracking_id", number)), any(), anyInt()))
        .thenThrow(e);
  }

  private JsonNode savedItems() throws Exception {
    ArgumentCaptor<byte[]> file = ArgumentCaptor.forClass(byte[].class);
    verify(dumps).saveScrapedDump(eq(IssueImportSource.BBMP), file.capture(), anyInt());
    return json.readTree(file.getValue()).get("items");
  }

  @Test
  void looksUpEachNumberFromTheStartAndSavesTheComplaintsAsOneDump() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(IssueImportSource.BBMP))
        .thenReturn(List.of());
    when(scraper0.lookup(eq("smartoneblr-com"), eq("track_issue"), anyMap(), isNull(), anyInt()))
        .thenAnswer(
            inv -> {
              Map<?, ?> input = inv.getArgument(2);
              return switch ((String) input.get("tracking_id")) {
                case "100" -> found("OPEN", "3rd Cross, Jakkur");
                case "101" -> found("CLOSED", null);
                default -> throw notFound();
              };
            });
    when(geocoder.forwardGeocode("3rd Cross, Jakkur, Bengaluru, Karnataka"))
        .thenReturn(new GoogleMapsGeocodingService.ForwardGeocodeResult(13.07, 77.6, null));
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(3L).build());

    service(100L, 50, 3).scrape(IssueImportSource.BBMP);

    JsonNode items = savedItems();
    verify(dumps).saveScrapedDump(eq(IssueImportSource.BBMP), any(), eq(2));
    assertEquals(2, items.size());
    JsonNode first = items.get(0);
    assertEquals("100", first.get("tracking_id").asText());
    assertEquals("OPEN", first.get("status").asText());
    assertEquals("Road Maintenance(Engg)", first.get("category").asText());
    assertEquals("Potholes", first.get("sub_category").asText());
    assertEquals("Big pothole", first.get("description").asText());
    assertEquals("21/12/2026 12:11", first.get("created_at").asText());
    assertEquals("Jakkur/17", first.get("ward").asText());
    assertEquals("https://s3.example/p.jpg", first.get("media_url").asText());
    assertEquals(13.07, first.get("latitude").asDouble());
    assertEquals(77.6, first.get("longitude").asDouble());
    // No address: no coordinates, so the import skips it as "no location".
    assertTrue(items.get(1).get("latitude").isNull());
    // 2 found, then 3 in a row not found.
    verify(scraper0, times(5)).lookup(any(), any(), anyMap(), any(), anyInt());
  }

  @Test
  void theFileNeverKeepsTheAddressOrTheStaffDetails() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    when(scraper0.lookup(any(), any(), anyMap(), any(), anyInt()))
        .thenReturn(found("OPEN", "12 MG Road, Bengaluru"))
        .thenThrow(notFound());
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(1L).build());

    service(7L, 50, 1).scrape(IssueImportSource.BBMP);

    JsonNode item = savedItems().get(0);
    assertFalse(item.has("address"));
    assertFalse(item.has("meta_data"));
    assertFalse(item.toString().contains("9999999999"));
    // An address already naming the city is geocoded as it is.
    verify(geocoder).forwardGeocode("12 MG Road, Bengaluru");
  }

  @Test
  void laterRunsContinueAfterTheHighestNumberSaved() throws Exception {
    DataDump older = DataDump.builder().id(1L).gcsUrl("gs://b/older.json").build();
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(IssueImportSource.BBMP))
        .thenReturn(List.of(older));
    when(gcs.readObject("gs://b/older.json"))
        .thenReturn(
            "{\"items\": [{\"tracking_id\": \"205\"}, {\"tracking_id\": \"209\"}]}"
                .getBytes(StandardCharsets.UTF_8));
    when(scraper0.lookup(any(), any(), anyMap(), any(), anyInt())).thenThrow(notFound());

    // The configured start (100) is ignored once a dump exists.
    assertNull(service(100L, 50, 2).scrape(IssueImportSource.BBMP));

    verify(scraper0).lookup(any(), any(), eq(Map.of("tracking_id", "210")), any(), anyInt());
    verify(scraper0).lookup(any(), any(), eq(Map.of("tracking_id", "211")), any(), anyInt());
    verify(scraper0, times(2)).lookup(any(), any(), anyMap(), any(), anyInt());
  }

  @Test
  void theFirstRunNeedsAStartNumber() {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    assertThrows(
        IllegalStateException.class, () -> service(null, 50, 2).scrape(IssueImportSource.BBMP));
    verify(scraper0, never()).lookup(any(), any(), anyMap(), any(), anyInt());
  }

  @Test
  void nothingFoundSavesNoDump() {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    when(scraper0.lookup(any(), any(), anyMap(), any(), anyInt())).thenThrow(notFound());

    assertNull(service(100L, 50, 3).scrape(IssueImportSource.BBMP));
    verify(dumps, never()).saveScrapedDump(any(), any(), anyInt());
  }

  @Test
  void aStatusTheMappingDoesNotKnowIsKeptSoTheImportShowsIt() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    lookupFails(
        "100",
        new Scraper0Exception(
            422, Scraper0Exception.ACTION_FAILED, "Unknown grievance status: IN PROGRESS"));
    lookupFails("101", notFound());
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(1L).build());

    service(100L, 50, 1).scrape(IssueImportSource.BBMP);

    JsonNode item = savedItems().get(0);
    assertEquals("100", item.get("tracking_id").asText());
    assertEquals("IN PROGRESS", item.get("status").asText());
  }

  @Test
  void aScraper0FailureStopsTheRunAndKeepsWhatWasFound() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    lookup("100", found("OPEN", null));
    lookupFails("101", new Scraper0Exception(0, Scraper0Exception.UNREACHABLE, "scraper0 is down"));
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(1L).build());

    IssueScrapeService.ScrapeRun run = service(100L, 50, 5).run(IssueImportSource.BBMP);

    assertEquals(1, savedItems().size());
    verify(scraper0, times(2)).lookup(any(), any(), anyMap(), any(), anyInt());
    // The run says scraper0 cut it short, so the Cloud Run job can fail the night.
    assertEquals(1L, run.dump().getId());
    assertTrue(run.stoppedByScraper0());
    assertTrue(run.scraper0Failure().startsWith("scraper0 failed at 101"));
  }

  @Test
  void scraper0DownFromTheFirstLookupSavesNothingAndSaysSo() {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    lookupFails("100", new Scraper0Exception(0, Scraper0Exception.UNREACHABLE, "scraper0 is down"));

    IssueScrapeService.ScrapeRun run = service(100L, 50, 5).run(IssueImportSource.BBMP);

    assertNull(run.dump());
    assertTrue(run.stoppedByScraper0());
    verify(dumps, never()).saveScrapedDump(any(), any(), anyInt());
  }

  @Test
  void aRunThatEndsAtTheNewestComplaintWasNotStoppedByScraper0() {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    when(scraper0.lookup(any(), any(), anyMap(), any(), anyInt())).thenThrow(notFound());

    IssueScrapeService.ScrapeRun run = service(100L, 50, 3).run(IssueImportSource.BBMP);

    assertNull(run.dump());
    assertFalse(run.stoppedByScraper0());
  }

  @Test
  void aLateLookupIsTriedOnceMore() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    when(scraper0.lookup(any(), any(), eq(Map.of("tracking_id", "100")), any(), anyInt()))
        .thenThrow(new Scraper0Exception(202, Scraper0Exception.RUNNING, "still running"))
        .thenReturn(found("OPEN", null));
    lookupFails("101", notFound());
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(1L).build());

    service(100L, 50, 1).scrape(IssueImportSource.BBMP);

    assertEquals("100", savedItems().get(0).get("tracking_id").asText());
    verify(scraper0, times(2))
        .lookup(any(), any(), eq(Map.of("tracking_id", "100")), any(), anyInt());
  }

  @Test
  void aNumberLateTwiceCountsAsNotFoundAndTheRunGoesOn() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    lookupFails("100", new Scraper0Exception(0, Scraper0Exception.TIMEOUT, "no answer"));
    lookup("101", found("CLOSED", null));
    lookupFails("102", new Scraper0Exception(202, Scraper0Exception.RUNNING, "still running"));
    lookupFails("103", notFound());
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(1L).build());

    service(100L, 50, 2).scrape(IssueImportSource.BBMP);

    JsonNode items = savedItems();
    assertEquals(1, items.size());
    assertEquals("101", items.get(0).get("tracking_id").asText());
    // 100 and 102 tried twice each; 102 (late) and 103 (not found) make 2 in a row, so it stops.
    verify(scraper0, times(2))
        .lookup(any(), any(), eq(Map.of("tracking_id", "100")), any(), anyInt());
    verify(scraper0, times(2))
        .lookup(any(), any(), eq(Map.of("tracking_id", "102")), any(), anyInt());
    verify(scraper0, times(6)).lookup(any(), any(), anyMap(), any(), anyInt());
  }

  @Test
  void aMissingTrackIssueActionIsAnError() {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    when(scraper0.lookup(any(), any(), anyMap(), any(), anyInt()))
        .thenThrow(
            new Scraper0Exception(
                404, Scraper0Exception.ACTION_NOT_AVAILABLE, "no locked version"));

    assertThrows(
        Scraper0Exception.class, () -> service(100L, 50, 5).scrape(IssueImportSource.BBMP));
    verify(dumps, never()).saveScrapedDump(any(), any(), anyInt());
  }

  @Test
  void aRunStopsAtItsLookupAndTimeLimits() throws Exception {
    when(dumpRepository.findBySourceOrderByCreatedAtDesc(any())).thenReturn(List.of());
    when(scraper0.lookup(any(), any(), anyMap(), any(), anyInt())).thenReturn(found("OPEN", null));
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(1L).build());

    service(100L, 3, 5).scrape(IssueImportSource.BBMP);
    verify(scraper0, times(3)).lookup(any(), any(), anyMap(), any(), anyInt());

    // Past its time limit, a run makes no lookups.
    IssueScrapeService late = service(100L, 50, 5);
    Instant start = Instant.parse("2026-12-24T02:00:00Z");
    late.setClock(
        new Clock() {
          private int calls;

          @Override
          public ZoneOffset getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(java.time.ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            // The first call sets the limit; every later one is 26 minutes on.
            return calls++ == 0 ? start : start.plusSeconds(26 * 60);
          }
        });
    assertNull(late.scrape(IssueImportSource.BBMP));
    verify(scraper0, times(3)).lookup(any(), any(), anyMap(), any(), anyInt());
  }

  @Test
  void onlyBbmpIsScraped() {
    assertThrows(
        IllegalArgumentException.class, () -> service(100L, 50, 5).scrape(IssueImportSource.TYG));
    verify(scraper0, never()).lookup(any(), any(), anyMap(), any(), anyInt());
  }
}
