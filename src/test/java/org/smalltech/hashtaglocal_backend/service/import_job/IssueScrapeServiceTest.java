package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Client;

/** Part 2: the daily scrape gets BBMP complaints from scraper0 and saves them as a dump. */
class IssueScrapeServiceTest {

  private final ObjectMapper json = new ObjectMapper();
  private final Scraper0Client scraper0 = mock(Scraper0Client.class);
  private final DataDumpService dumps = mock(DataDumpService.class);
  private final IssueScrapeService service = new IssueScrapeService(scraper0, dumps, json);

  @Test
  void savesTheScrapedItemsAsAnUploadedDump() throws Exception {
    when(scraper0.readRaw(eq("smartoneblr-com"), eq("fetch_issues"), any()))
        .thenReturn(json.readTree("{\"items\": [{\"data\": {}}, {\"data\": {}}]}"));
    when(dumps.saveScrapedDump(any(), any(), anyInt()))
        .thenReturn(DataDump.builder().id(3L).build());

    service.scrape(IssueImportSource.BBMP);

    ArgumentCaptor<byte[]> file = ArgumentCaptor.forClass(byte[].class);
    verify(dumps).saveScrapedDump(eq(IssueImportSource.BBMP), file.capture(), eq(2));
    assertEquals(2, json.readTree(file.getValue()).get("items").size());
  }

  @Test
  void onlyBbmpIsScraped() {
    assertThrows(IllegalArgumentException.class, () -> service.scrape(IssueImportSource.TYG));
    verify(scraper0, never()).readRaw(any(), any(), any());
  }

  @Test
  void aReplyWithoutItemsSavesNothing() throws Exception {
    when(scraper0.readRaw(any(), any(), any())).thenReturn(json.readTree("{}"));
    assertThrows(IllegalStateException.class, () -> service.scrape(IssueImportSource.BBMP));
    verify(dumps, never()).saveScrapedDump(any(), any(), anyInt());
  }
}
