package org.smalltech.hashtaglocal_backend.job;

import java.sql.SQLException;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.config.TimeConstants;
import org.smalltech.hashtaglocal_backend.service.news.NewsRunService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Collects news once a day for every locality. On Cloud Run, Cloud Scheduler calls {@code POST
 * /jobs/news} several times each morning; every call takes the localities that did not run yet that
 * day. The in-process timer is off unless {@code NEWS_CRON} is set, so a developer's machine does
 * not spend search credits by itself. Ops can also run one locality.
 */
@Component
@RequiredArgsConstructor
public class NewsJob {

  public static final String NAME = "news";

  private final NewsRunService newsRunService;
  private final JobLock jobLock;

  /** For {@code POST /jobs/news}, which holds the lock. Fails loudly, so an alert can go out. */
  public void run() {
    if (!newsRunService.run()) {
      throw new IllegalStateException("news collected nothing; Ops → News → Setup says why");
    }
  }

  @Scheduled(cron = "${news.cron}", zone = TimeConstants.APP_ZONE_ID)
  void runOnTimer() {
    exclusively(newsRunService::run);
  }

  /**
   * Runs one locality now, inside the caller's request, under the same lock as the scheduled runs.
   * False when a run was already in progress. How it went is in the locality's last status.
   */
  public boolean runNow(Long localityId) {
    return exclusively(() -> newsRunService.run(localityId));
  }

  private boolean exclusively(Runnable run) {
    try {
      return jobLock.runExclusive(NAME, run);
    } catch (SQLException e) {
      throw new IllegalStateException("could not take the " + NAME + " job lock", e);
    }
  }
}
