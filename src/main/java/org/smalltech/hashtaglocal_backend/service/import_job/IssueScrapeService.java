package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Client;
import org.springframework.stereotype.Service;

/**
 * Daily scrape (API design, Part 2): gets the BBMP complaints through scraper0, puts them in a file
 * in GCS and saves the dump as UPLOADED. It does not import them; Ops does (Part 3).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IssueScrapeService {

  /** BBMP Sahaaya is the SmartOne BLR site in scraper0. */
  static final String BBMP_SITE = "smartoneblr-com";

  /** The list action the doc says scraper0 still has to add. */
  static final String BBMP_ACTION = "fetch_issues";

  private final Scraper0Client scraper0Client;
  private final DataDumpService dataDumpService;
  private final ObjectMapper objectMapper;

  public DataDump scrape(IssueImportSource source) {
    if (source != IssueImportSource.BBMP) {
      throw new IllegalArgumentException("only BBMP is scraped, not " + source);
    }
    JsonNode data = scraper0Client.readRaw(BBMP_SITE, BBMP_ACTION, Map.of());
    JsonNode items = data.get("items");
    if (items == null || !items.isArray()) {
      throw new IllegalStateException("scraper0 returned no items list for " + BBMP_ACTION);
    }
    ObjectNode file = objectMapper.createObjectNode();
    file.set("items", items);
    DataDump dump = dataDumpService.saveScrapedDump(source, toBytes(file), items.size());
    log.info("[IMPORT] {} scraped: {} complaints in dump {}", source, items.size(), dump.getId());
    return dump;
  }

  private byte[] toBytes(JsonNode file) {
    try {
      return objectMapper.writeValueAsBytes(file);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("could not write the scraped file", e);
    }
  }
}
