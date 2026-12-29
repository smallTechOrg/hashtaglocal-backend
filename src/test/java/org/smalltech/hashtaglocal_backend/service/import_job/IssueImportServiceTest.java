package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.smalltech.hashtaglocal_backend.dto.ImportStartedResponseDTO;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Part 3: Import TYG / Import BBMP finds all new files and runs one job for each. */
class IssueImportServiceTest {

  private IssueImportJobRepository jobs;
  private DataDumpRepository dumps;
  private IssueImportJobRunner runner;
  private IssueImportService service;
  private final List<IssueImportJob> savedJobs = new ArrayList<>();

  @BeforeEach
  void setUp() {
    jobs = mock(IssueImportJobRepository.class);
    dumps = mock(DataDumpRepository.class);
    runner = mock(IssueImportJobRunner.class);
    AtomicLong ids = new AtomicLong(100);
    when(jobs.save(any()))
        .thenAnswer(
            inv -> {
              IssueImportJob job = inv.getArgument(0);
              job.setId(ids.incrementAndGet());
              savedJobs.add(job);
              return job;
            });
    // No executor: the jobs run inline, so the test can check them.
    service =
        new IssueImportService(
            jobs,
            dumps,
            new IssueSourceMappers(List.of(new TygIssueMapper(), new BbmpIssueMapper())),
            runner,
            null);
  }

  private static DataDump file(long id) {
    return DataDump.builder()
        .id(id)
        .source(IssueImportSource.BBMP)
        .status(DataDump.Status.UPLOADED)
        .build();
  }

  @Test
  void runsOneJobForEachNewFileOldestFirst() {
    when(dumps.findBySourceAndStatusAndIsActiveTrueOrderByCreatedAtAsc(
            IssueImportSource.BBMP, DataDump.Status.UPLOADED))
        .thenReturn(List.of(file(7L), file(8L), file(9L)));

    ImportStartedResponseDTO response = service.startImport(IssueImportSource.BBMP);

    assertEquals(List.of(101L, 102L, 103L), response.getJobIds());
    assertEquals(IssueImportJob.JobStatus.RUNNING, response.getStatus());
    assertEquals(List.of(7L), savedJobs.get(0).getDataDumpIds());
    assertEquals(List.of(8L), savedJobs.get(1).getDataDumpIds());
    assertEquals(List.of(9L), savedJobs.get(2).getDataDumpIds());
    savedJobs.forEach(j -> assertEquals(IssueImportSource.BBMP, j.getSource()));
    savedJobs.forEach(j -> assertEquals(BbmpIssueMapper.VERSION, j.getMapperVersion()));
    InOrder order = inOrder(runner);
    order.verify(runner).run(101L);
    order.verify(runner).run(102L);
    order.verify(runner).run(103L);
  }

  @Test
  void noNewFilesIsNotFound() {
    when(dumps.findBySourceAndStatusAndIsActiveTrueOrderByCreatedAtAsc(any(), any()))
        .thenReturn(List.of());

    ResponseStatusException e =
        assertThrows(
            ResponseStatusException.class, () -> service.startImport(IssueImportSource.TYG));
    assertEquals(HttpStatus.NOT_FOUND, e.getStatusCode());
    verify(jobs, never()).save(any());
  }

  private static IssueImportJob runningJob(long id, java.time.LocalDateTime lastSaved) {
    return IssueImportJob.builder()
        .id(id)
        .source(IssueImportSource.TYG)
        .status(IssueImportJob.JobStatus.RUNNING)
        .dataDumpIds(List.of(id))
        .updatedAt(lastSaved)
        .build();
  }

  @Test
  void aRunningImportForThePlatformIsAConflict() {
    when(jobs.findBySourceAndStatus(IssueImportSource.TYG, IssueImportJob.JobStatus.RUNNING))
        .thenReturn(List.of(runningJob(5L, java.time.LocalDateTime.now().minusMinutes(1))));

    assertThrows(IllegalStateException.class, () -> service.startImport(IssueImportSource.TYG));
    verify(jobs, never()).save(any());
  }

  @Test
  void anImportStillWorkingThroughEarlierFilesIsAConflict() {
    // One click, two files: the first job is saving progress, the second waits its turn.
    java.time.LocalDateTime now = java.time.LocalDateTime.now();
    when(jobs.findBySourceAndStatus(IssueImportSource.TYG, IssueImportJob.JobStatus.RUNNING))
        .thenReturn(
            List.of(runningJob(5L, now.minusSeconds(5)), runningJob(6L, now.minusHours(2))));

    assertThrows(IllegalStateException.class, () -> service.startImport(IssueImportSource.TYG));
    verify(jobs, never()).save(any());
  }

  @Test
  void aStoppedImportIsMarkedFailedAndItsFileImportedAgain() {
    IssueImportJob stuck = runningJob(5L, java.time.LocalDateTime.now().minusMinutes(31));
    when(jobs.findBySourceAndStatus(IssueImportSource.TYG, IssueImportJob.JobStatus.RUNNING))
        .thenReturn(List.of(stuck));
    // The stopped job's file was never marked done, so it is still a new file.
    when(dumps.findBySourceAndStatusAndIsActiveTrueOrderByCreatedAtAsc(
            IssueImportSource.TYG, DataDump.Status.UPLOADED))
        .thenReturn(List.of(file(5L)));

    ImportStartedResponseDTO response = service.startImport(IssueImportSource.TYG);

    assertEquals(IssueImportJob.JobStatus.FAILED, stuck.getStatus());
    assertNotNull(stuck.getCompletedAt());
    assertEquals(1, response.getJobIds().size(), "a new job imports the file again");
    verify(runner).run(response.getJobIds().get(0));
  }

  @Test
  void blrPagesCannotBeImported() {
    assertThrows(
        IllegalArgumentException.class, () -> service.startImport(IssueImportSource.BLR_PAGES));
  }
}
