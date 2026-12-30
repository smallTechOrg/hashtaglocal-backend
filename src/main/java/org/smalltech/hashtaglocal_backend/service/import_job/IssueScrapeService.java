package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.smalltech.hashtaglocal_backend.service.GoogleMapsGeocodingService;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Client;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Exception;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Daily scrape (API design, Part 2): gets new BBMP Sahaaya complaints through scraper0, puts them
 * in a file in GCS and saves the dump as UPLOADED. It does not import them; Ops does (Part 3).
 *
 * <p>BBMP has no public list of complaints, so each complaint is looked up by its number with
 * scraper0's {@code track_issue} action on SmartOne BLR, which returns the complaint's status and
 * its applicant details. Complaint numbers are sequential: a run starts after the highest number
 * already saved in a BBMP dump (or at {@code issueimport.bbmp.start-number} the first time) and
 * counts up. It stops after {@code stop-after-missing} numbers in a row are not found (the newest
 * complaint), after {@code max-lookups} lookups, after {@code max-run-minutes}, or when scraper0
 * fails; the next run carries on from the highest number saved.
 *
 * <p>The portal gives an address, not coordinates: each complaint's address is geocoded with the
 * Google Geocoding API (as events are). The file keeps only the fields the importer maps, plus the
 * ward; the address itself and the staff details are not saved.
 */
@Service
@Slf4j
public class IssueScrapeService {

  /** BBMP Sahaaya complaints are read from the SmartOne BLR site in scraper0. */
  static final String BBMP_SITE = "smartoneblr-com";

  /** One complaint by its number: status and applicant details. */
  static final String BBMP_ACTION = "track_issue";

  /** Per lookup, as the portal issue tracking uses. */
  static final int LOOKUP_TIMEOUT_S = 120;

  /** How many of the newest BBMP dumps are read to find the highest number saved. */
  static final int DUMPS_TO_CHECK = 5;

  private static final String UNKNOWN_STATUS = "unknown grievance status:";

  private final Scraper0Client scraper0Client;
  private final DataDumpService dataDumpService;
  private final DataDumpRepository dataDumpRepository;
  private final GCSService gcsService;
  private final GoogleMapsGeocodingService geocodingService;
  private final ObjectMapper objectMapper;
  private final Long startNumber;
  private final int maxLookups;
  private final int stopAfterMissing;
  private final Duration maxRunTime;
  private Clock clock = Clock.systemUTC();

  @Autowired
  public IssueScrapeService(
      Scraper0Client scraper0Client,
      DataDumpService dataDumpService,
      DataDumpRepository dataDumpRepository,
      GCSService gcsService,
      GoogleMapsGeocodingService geocodingService,
      ObjectMapper objectMapper,
      @Value("${issueimport.bbmp.start-number:}") Long startNumber,
      @Value("${issueimport.bbmp.max-lookups:1500}") int maxLookups,
      @Value("${issueimport.bbmp.stop-after-missing:25}") int stopAfterMissing,
      @Value("${issueimport.bbmp.max-run-minutes:25}") int maxRunMinutes) {
    this.scraper0Client = scraper0Client;
    this.dataDumpService = dataDumpService;
    this.dataDumpRepository = dataDumpRepository;
    this.gcsService = gcsService;
    this.geocodingService = geocodingService;
    this.objectMapper = objectMapper;
    this.startNumber = startNumber;
    this.maxLookups = maxLookups;
    this.stopAfterMissing = stopAfterMissing;
    this.maxRunTime = Duration.ofMinutes(maxRunMinutes);
  }

  /** For tests: the clock the run's time limit is measured on. */
  void setClock(Clock clock) {
    this.clock = clock;
  }

  /**
   * How a scrape ended.
   *
   * @param dump the new dump, or null when no new complaint was found
   * @param scraper0Failure why scraper0 failed when that stopped the run early (what was found
   *     before it is still saved), else null
   */
  public record ScrapeRun(DataDump dump, String scraper0Failure) {
    public boolean stoppedByScraper0() {
      return scraper0Failure != null;
    }
  }

  /**
   * Looks up the complaints after the highest number saved and saves them as one dump.
   *
   * @return the new dump, or null when no new complaint was found
   */
  public DataDump scrape(IssueImportSource source) {
    return run(source).dump();
  }

  /** As {@link #scrape}, and says whether a scraper0 failure ended the run early. */
  public ScrapeRun run(IssueImportSource source) {
    if (source != IssueImportSource.BBMP) {
      throw new IllegalArgumentException("only BBMP is scraped, not " + source);
    }
    long first = firstNumber();
    Instant stopAt = clock.instant().plus(maxRunTime);
    ArrayNode items = objectMapper.createArrayNode();
    int missingInARow = 0;
    int lookups = 0;
    long number = first;
    String stoppedBecause = "the lookup limit (" + maxLookups + ")";
    String scraper0Failure = null;
    for (; lookups < maxLookups; lookups++, number++) {
      if (missingInARow >= stopAfterMissing) {
        stoppedBecause = missingInARow + " numbers in a row not found";
        break;
      }
      if (!clock.instant().isBefore(stopAt)) {
        stoppedBecause = "the time limit (" + maxRunTime.toMinutes() + " min)";
        break;
      }
      String trackingId = Long.toString(number);
      try {
        JsonNode output = lookupWithOneRetry(trackingId);
        if (output == null) {
          // Slow twice: counted as not found, so one stuck number doesn't end the run.
          missingInARow++;
          continue;
        }
        items.add(item(trackingId, output));
        missingInARow = 0;
      } catch (Scraper0Exception e) {
        if (e.isNotOnboarded()) {
          throw e;
        }
        String status = unknownStatus(e);
        if (status != null) {
          // It exists but its status isn't one the mapping knows: kept, so the import shows it as
          // FAILED with the word instead of losing it.
          items.add(
              objectMapper.createObjectNode().put("tracking_id", trackingId).put("status", status));
          missingInARow = 0;
        } else if (isNotFound(e)) {
          missingInARow++;
        } else {
          scraper0Failure = "scraper0 failed at " + trackingId + ": " + e.describe();
          stoppedBecause = scraper0Failure;
          log.warn("[IMPORT] BBMP scrape stopped at {}: {}", trackingId, e.describe());
          break;
        }
      }
    }
    log.info(
        "[IMPORT] BBMP scrape: {} lookups from {}, {} complaints found, stopped at {}",
        lookups,
        first,
        items.size(),
        stoppedBecause);
    if (items.isEmpty()) {
      return new ScrapeRun(null, scraper0Failure);
    }
    ObjectNode file = objectMapper.createObjectNode();
    file.set("items", items);
    DataDump dump = dataDumpService.saveScrapedDump(source, toBytes(file), items.size());
    log.info("[IMPORT] BBMP scraped: {} complaints in dump {}", items.size(), dump.getId());
    return new ScrapeRun(dump, scraper0Failure);
  }

  /**
   * Looks up one complaint. When scraper0 answers late (still running, or timed out) the lookup is
   * tried once more.
   *
   * @return the complaint, or null when both tries were late
   */
  private JsonNode lookupWithOneRetry(String trackingId) {
    for (int attempt = 1; ; attempt++) {
      try {
        return scraper0Client.lookup(
            BBMP_SITE, BBMP_ACTION, Map.of("tracking_id", trackingId), null, LOOKUP_TIMEOUT_S);
      } catch (Scraper0Exception e) {
        if (!isLate(e)) {
          throw e;
        }
        log.warn("[IMPORT] BBMP lookup {} late (try {}): {}", trackingId, attempt, e.describe());
        if (attempt == 2) {
          return null;
        }
      }
    }
  }

  /** scraper0 did not finish the lookup in time: still running, or no answer. */
  static boolean isLate(Scraper0Exception e) {
    return Scraper0Exception.RUNNING.equals(e.getCode())
        || Scraper0Exception.TIMEOUT.equals(e.getCode());
  }

  /** The number after the highest one in the newest BBMP dumps, else the configured start. */
  long firstNumber() {
    Long highest = highestSaved();
    if (highest != null) {
      return highest + 1;
    }
    if (startNumber == null) {
      throw new IllegalStateException(
          "no BBMP dump yet: set issueimport.bbmp.start-number (ISSUEIMPORT_BBMP_START_NUMBER)"
              + " to the complaint number the first scrape starts at");
    }
    return startNumber;
  }

  private Long highestSaved() {
    List<DataDump> dumps =
        dataDumpRepository.findBySourceOrderByCreatedAtDesc(IssueImportSource.BBMP);
    Long highest = null;
    int checked = 0;
    for (DataDump dump : dumps) {
      if (checked >= DUMPS_TO_CHECK) {
        break;
      }
      if (dump.getGcsUrl() == null || dump.getGcsUrl().isBlank()) {
        continue;
      }
      checked++;
      JsonNode items;
      try {
        items = objectMapper.readTree(gcsService.readObject(dump.getGcsUrl())).path("items");
      } catch (IOException | RuntimeException e) {
        log.warn("[IMPORT] could not read BBMP dump {}: {}", dump.getId(), e.getMessage());
        continue;
      }
      for (JsonNode item : items) {
        try {
          long n = Long.parseLong(item.path("tracking_id").asText());
          highest = highest == null ? n : Math.max(highest, n);
        } catch (NumberFormatException ignored) {
          // not a complaint number
        }
      }
    }
    return highest;
  }

  /**
   * One complaint in the file, with the field names of the tech design's Data Mapping. The location
   * is the geocoded address; the address itself is not kept.
   */
  ObjectNode item(String trackingId, JsonNode output) {
    JsonNode details = output.path("applicant_details");
    ObjectNode item = objectMapper.createObjectNode();
    item.put("tracking_id", trackingId);
    item.put("status", text(output, "status"));
    item.put("category", text(details, "category"));
    item.put("sub_category", text(details, "sub_category"));
    item.put("description", text(details, "description"));
    item.put("created_at", text(details, "created_at"));
    item.put("ward", text(details, "ward"));
    item.put("media_url", text(details, "image_url"));
    GoogleMapsGeocodingService.ForwardGeocodeResult point = geocode(text(details, "address"));
    if (point != null) {
      item.put("latitude", point.lat());
      item.put("longitude", point.lng());
    } else {
      item.putNull("latitude");
      item.putNull("longitude");
    }
    return item;
  }

  private GoogleMapsGeocodingService.ForwardGeocodeResult geocode(String address) {
    if (address == null) {
      return null;
    }
    String lower = address.toLowerCase(Locale.ROOT);
    String query =
        lower.contains("bengaluru") || lower.contains("bangalore")
            ? address
            : address + ", Bengaluru, Karnataka";
    try {
      return geocodingService.forwardGeocode(query);
    } catch (RuntimeException e) {
      log.warn("[IMPORT] BBMP address not geocoded: {}", e.getMessage());
      return null;
    }
  }

  /** The portal's word when track_issue refused a status it doesn't map, else null. */
  static String unknownStatus(Scraper0Exception e) {
    String message = e.getMessage();
    if (!Scraper0Exception.ACTION_FAILED.equals(e.getCode()) || message == null) {
      return null;
    }
    int at = message.toLowerCase(Locale.ROOT).indexOf(UNKNOWN_STATUS);
    if (at < 0) {
      return null;
    }
    String word = message.substring(at + UNKNOWN_STATUS.length()).trim();
    return word.isEmpty() ? null : word;
  }

  /** track_issue's "Complaint details not found" (no complaint with this number yet). */
  static boolean isNotFound(Scraper0Exception e) {
    String message = e.getMessage();
    return Scraper0Exception.ACTION_FAILED.equals(e.getCode())
        && message != null
        && message.toLowerCase(Locale.ROOT).contains("not found");
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) {
      return null;
    }
    String s = value.asText().trim();
    return s.isEmpty() || s.equals("--") ? null : s;
  }

  private byte[] toBytes(JsonNode file) {
    try {
      return objectMapper.writeValueAsBytes(file);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("could not write the scraped file", e);
    }
  }
}
