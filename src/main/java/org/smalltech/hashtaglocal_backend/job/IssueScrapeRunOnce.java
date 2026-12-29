package org.smalltech.hashtaglocal_backend.job;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueScrapeService;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueScrapeService.ScrapeRun;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Scrape-only mode for the Cloud Run job (tech design, API design Part 2): when {@code
 * issueimport.run-once} names a platform ({@code ISSUEIMPORT_RUN_ONCE=BBMP}), the app runs that
 * platform's scrape once after starting and then exits. The API service never sets it, so there
 * this class does not exist.
 *
 * <p>Exit code 0: the run finished (with or without new complaints), or the platform's scrape is
 * switched off ({@code issueimport.bbmp.enabled=false}, as {@code POST /jobs/scrape/BBMP} answers
 * then). Exit code 1: the run failed, scraper0 failed and cut it short (what was found before is
 * still saved), or another run held the lock. So a night when scraper0 is down shows as a failed
 * execution, not a quiet one.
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
  private final Environment environment;
  private final String source;
  private IntConsumer exit = System::exit;

  public IssueScrapeRunOnce(
      IssueScrapeService issueScrapeService,
      JobLock lock,
      ConfigurableApplicationContext context,
      Environment environment,
      @Value("${issueimport.run-once}") String source) {
    this.issueScrapeService = issueScrapeService;
    this.lock = lock;
    this.context = context;
    this.environment = environment;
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
      platform = IssueImportSource.valueOf(source.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      log.error("[IMPORT] run-once: unknown platform '{}'", source);
      return 1;
    }
    String enabledKey = "issueimport." + platform.name().toLowerCase(Locale.ROOT) + ".enabled";
    if (!environment.getProperty(enabledKey, Boolean.class, false)) {
      log.warn("[IMPORT] run-once: the {} scrape is switched off ({}=false)", platform, enabledKey);
      return 0;
    }
    try {
      AtomicReference<ScrapeRun> result = new AtomicReference<>();
      boolean ran =
          lock.runExclusive(
              "scrape/" + platform, () -> result.set(issueScrapeService.run(platform)));
      if (!ran) {
        log.error("[IMPORT] run-once: a {} scrape is already running", platform);
        return 1;
      }
      ScrapeRun run = result.get();
      String saved = run.dump() == null ? "no new complaints" : "dump " + run.dump().getId();
      if (run.stoppedByScraper0()) {
        log.error(
            "[IMPORT] run-once {} scrape cut short ({}): {}", platform, saved, run.scraper0Failure());
        return 1;
      }
      log.info("[IMPORT] run-once {} scrape finished: {}", platform, saved);
      return 0;
    } catch (Exception e) {
      log.error("[IMPORT] run-once {} scrape failed", platform, e);
      return 1;
    }
  }
}
