package org.smalltech.hashtaglocal_backend.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.service.news.NewsRunService;

class NewsJobTest {

  private final NewsRunService runs = mock(NewsRunService.class);
  private final JobLock lock = mock(JobLock.class);
  private final NewsJob job = new NewsJob(runs, lock);

  @Test
  void theScheduledJobFailsWhenNothingWasCollected() {
    when(runs.run()).thenReturn(true).thenReturn(false);
    job.run();
    assertThatThrownBy(job::run).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void runNowRunsOnlyUnderTheLock() throws SQLException {
    when(lock.runExclusive(eq("news"), any())).thenReturn(false);
    assertThat(job.runNow(7L)).isFalse();
    verify(runs, never()).run(7L);

    when(lock.runExclusive(eq("news"), any()))
        .thenAnswer(
            call -> {
              call.<Runnable>getArgument(1).run();
              return true;
            });
    assertThat(job.runNow(7L)).isTrue();
    verify(runs).run(7L);
  }
}
