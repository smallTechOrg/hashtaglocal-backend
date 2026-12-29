package org.smalltech.hashtaglocal_backend.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueScrapeService;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueScrapeService.ScrapeRun;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

/** Scrape-only mode for the Cloud Run job: one scrape, then exit with 0 or 1. */
class IssueScrapeRunOnceTest {

  private final IssueScrapeService scrapes = mock(IssueScrapeService.class);
  private final JobLock lock = mock(JobLock.class);
  private final ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
  private final MockEnvironment environment =
      new MockEnvironment().withProperty("issueimport.bbmp.enabled", "true");

  @BeforeEach
  void lockIsFree() throws SQLException {
    when(lock.runExclusive(anyString(), any()))
        .thenAnswer(
            inv -> {
              ((Runnable) inv.getArgument(1)).run();
              return true;
            });
  }

  private IssueScrapeRunOnce runOnce(String source) {
    return new IssueScrapeRunOnce(scrapes, lock, context, environment, source);
  }

  private static ScrapeRun finished(DataDump dump) {
    return new ScrapeRun(dump, null);
  }

  @Test
  void aFinishedScrapeExitsWithZero() throws Exception {
    when(scrapes.run(IssueImportSource.BBMP))
        .thenReturn(finished(DataDump.builder().id(4L).build()));
    AtomicInteger code = new AtomicInteger(-1);
    IssueScrapeRunOnce runner = runOnce("BBMP");
    runner.setExit(code::set);

    runner.run(null);

    assertEquals(0, code.get());
    verify(lock).runExclusive(eq("scrape/BBMP"), any());
    verify(context).close();
  }

  @Test
  void noNewComplaintsIsStillAFinishedRun() {
    when(scrapes.run(IssueImportSource.BBMP)).thenReturn(finished(null));
    assertEquals(0, runOnce("bbmp").scrapeOnce());
  }

  @Test
  void scraper0BeingDownIsAFailedRun() {
    when(scrapes.run(IssueImportSource.BBMP))
        .thenReturn(new ScrapeRun(null, "scraper0 failed at 100: unreachable"));
    assertEquals(1, runOnce("BBMP").scrapeOnce());
  }

  @Test
  void aRunCutShortByScraper0IsAFailedRunEvenWithADump() {
    when(scrapes.run(IssueImportSource.BBMP))
        .thenReturn(
            new ScrapeRun(DataDump.builder().id(5L).build(), "scraper0 failed at 140: timeout"));
    assertEquals(1, runOnce("BBMP").scrapeOnce());
  }

  @Test
  void aFailedScrapeExitsWithOne() {
    when(scrapes.run(IssueImportSource.BBMP)).thenThrow(new IllegalStateException("no start"));
    assertEquals(1, runOnce("BBMP").scrapeOnce());
  }

  @Test
  void aSwitchedOffScrapeDoesNothingAndExitsWithZero() throws SQLException {
    environment.setProperty("issueimport.bbmp.enabled", "false");
    assertEquals(0, runOnce("BBMP").scrapeOnce());
    verify(lock, never()).runExclusive(anyString(), any());
    verify(scrapes, never()).run(any());
  }

  @Test
  void theScrapeIsOffUnlessSwitchedOn() {
    IssueScrapeRunOnce runner =
        new IssueScrapeRunOnce(scrapes, lock, context, new MockEnvironment(), "BBMP");
    assertEquals(0, runner.scrapeOnce());
    verify(scrapes, never()).run(any());
  }

  @Test
  void aScrapeAlreadyRunningExitsWithOneAndDoesNothing() throws SQLException {
    doReturn(false).when(lock).runExclusive(anyString(), any());
    assertEquals(1, runOnce("BBMP").scrapeOnce());
    verify(scrapes, never()).run(any());
  }

  @Test
  void anUnreachableDatabaseExitsWithOne() throws SQLException {
    doThrow(new SQLException("down")).when(lock).runExclusive(anyString(), any());
    assertEquals(1, runOnce("BBMP").scrapeOnce());
  }

  @Test
  void anUnknownPlatformExitsWithOne() {
    assertEquals(1, runOnce("XYZ").scrapeOnce());
    verify(scrapes, never()).run(any());
  }

  @Test
  void theApiServiceHasNoRunOnceMode() {
    ApplicationContextRunner contexts =
        new ApplicationContextRunner()
            .withBean(IssueScrapeService.class, () -> scrapes)
            .withBean(JobLock.class, () -> lock)
            .withUserConfiguration(IssueScrapeRunOnce.class);

    contexts.run(ctx -> assertThat(ctx).doesNotHaveBean(IssueScrapeRunOnce.class));
    contexts
        .withPropertyValues("issueimport.run-once=BBMP")
        .run(ctx -> assertThat(ctx).hasSingleBean(IssueScrapeRunOnce.class));
  }

  @Test
  void theJobsEnvironmentVariableTurnsItOn() {
    new ApplicationContextRunner()
        .withBean(IssueScrapeService.class, () -> scrapes)
        .withBean(JobLock.class, () -> lock)
        .withUserConfiguration(IssueScrapeRunOnce.class)
        .withInitializer(
            ctx ->
                ctx.getEnvironment()
                    .getPropertySources()
                    .addFirst(
                        new SystemEnvironmentPropertySource(
                            "systemEnvironment", Map.of("ISSUEIMPORT_RUN_ONCE", "BBMP"))))
        .run(ctx -> assertThat(ctx).hasSingleBean(IssueScrapeRunOnce.class));
  }

  @Test
  void theDeploysEnabledVariableSwitchesItOn() {
    new ApplicationContextRunner()
        .withBean(IssueScrapeService.class, () -> scrapes)
        .withBean(JobLock.class, () -> lock)
        .withUserConfiguration(IssueScrapeRunOnce.class)
        .withPropertyValues("issueimport.run-once=BBMP")
        .withInitializer(
            ctx ->
                ctx.getEnvironment()
                    .getPropertySources()
                    .addFirst(
                        new SystemEnvironmentPropertySource(
                            "systemEnvironment", Map.of("ISSUEIMPORT_BBMP_ENABLED", "true"))))
        .run(
            ctx -> {
              when(scrapes.run(IssueImportSource.BBMP)).thenReturn(finished(null));
              assertEquals(0, ctx.getBean(IssueScrapeRunOnce.class).scrapeOnce());
              verify(scrapes).run(IssueImportSource.BBMP);
            });
  }
}
