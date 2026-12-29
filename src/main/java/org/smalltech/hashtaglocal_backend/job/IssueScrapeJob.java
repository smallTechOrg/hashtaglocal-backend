package org.smalltech.hashtaglocal_backend.job;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueScrapeService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily BBMP scrape (tech design, API design Part 2): looks up new complaints one number at a time
 * with scraper0's track_issue action. Off unless {@code issueimport.bbmp.enabled}. On Cloud Run,
 * Cloud Scheduler calls {@code POST /jobs/scrape/BBMP} instead of this timer.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "issueimport.bbmp.enabled", havingValue = "true")
public class IssueScrapeJob {

  private final IssueScrapeService issueScrapeService;

  @Scheduled(cron = "${issueimport.bbmp.cron:0 0 2 * * *}")
  public void runBbmp() {
    log.info("BBMP issue scrape started");
    issueScrapeService.scrape(IssueImportSource.BBMP);
  }
}
