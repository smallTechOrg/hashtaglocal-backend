package org.smalltech.hashtaglocal_backend.job;

import java.util.function.IntConsumer;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueScrapeService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

/**
 * Scrape-only mode for the Cloud Run job (tech design, API design Part 2): when {@code
 * issueimport.run-once} names a platform ({@code ISSUEIMPORT_RUN_ONCE=BBMP}), the app runs that
 * platform's scrape once after starting and then exits: code 0 when the run finished (with or
 * without new complaints), 1 when it failed or another run held the lock. The API service never
 * sets it, so there this class does not exist.
 *
 * <p>The run takes the same lock as {@code POST /jobs/scrape/BBMP}, so the job and a manual call
 * never scrape at the same time.
 */
@Component
@Slf4j
@ConditionalOnProperty(name = "issueimport.run-once")
public class IssueScrapeRunOnce implements ApplicationRunner {

  private final IssueScrapeService issueScrapeService;
  private final JobLock lock;
  private final ConfigurableApplicationContext context;
  private final String source;
  private IntConsumer exit = System::exit;

  public IssueScrapeRunOnce(
      IssueScrapeService issueScrapeService,
      JobLock lock,
      ConfigurableApplicationContext context,
      @Value("${issueimport.run-once}") String source) {
    this.issueScrapeService = issueScrapeService;
    this.lock = lock;
    this.context = context;
    this.source = source;
  }

  /** For tests: what is called with the exit code instead of {@link System#exit}. */
  void setExit(IntConsumer exit) {
    this.exit = exit;
  }

  @Override
  public void run(ApplicationArguments args) {
    int code = scrapeOnce();
    exit.accept(SpringApplication.exit(context, () -> code));
  }

  /** Runs the scrape once under the job lock; returns the process exit code. */
  int scrapeOnce() {
    IssueImportSource platform;
    try {
      platform = IssueImportSource.valueOf(source.trim().toUpperCase());
    } catch (IllegalArgumentException e) {
      log.error("[IMPORT] run-once: unknown platform '{}'", source);
      return 1;
    }
    try {
      boolean ran =
          lock.runExclusive(
              "scrape/" + platform,
              () -> {
                DataDump dump = issueScrapeService.scrape(platform);
                log.info(
                    "[IMPORT] run-once {} scrape finished: {}",
                    platform,
                    dump == null ? "no new complaints" : "dump " + dump.getId());
              });
      if (!ran) {
        log.error("[IMPORT] run-once: a {} scrape is already running", platform);
        return 1;
      }
      return 0;
    } catch (Exception e) {
      log.error("[IMPORT] run-once {} scrape failed", platform, e);
      return 1;
    }
  }
}
