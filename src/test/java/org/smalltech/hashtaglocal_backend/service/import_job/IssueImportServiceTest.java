package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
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
import org.smalltech.hashtaglocal_backend.job.JobLock;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Part 3: Import TYG finds all new files and runs one job for each. */
class IssueImportServiceTest {

  private IssueImportJobRepository jobs;
  private DataDumpRepository dumps;
  private IssueImportJobRunner runner;
  private JobLock lock;
  private IssueImportService service;
  private final List<IssueImportJob> savedJobs = new ArrayList<>();

  @BeforeEach
  void setUp() throws Exception {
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
    // The runner completes each job it runs; the service reads the jobs back for the result.
    doAnswer(
            inv -> {
              Long id = inv.getArgument(0);
              savedJobs.stream()
                  .filter(j -> j.getId().equals(id))
                  .forEach(j -> j.setStatus(IssueImportJob.JobStatus.COMPLETED));
              return null;
            })
        .when(runner)
        .run(anyLong());
    when(jobs.findAllById(any()))
        .thenAnswer(
            inv -> {
              Iterable<Long> wanted = inv.getArgument(0);
              List<Long> wantedIds = new ArrayList<>();
              wanted.forEach(wantedIds::add);
              return savedJobs.stream().filter(j -> wantedIds.contains(j.getId())).toList();
            });
    // No other import holds the lock: the import runs.
    lock = mock(JobLock.class);
    when(lock.runExclusive(eq("import/TYG"), any()))
        .thenAnswer(
            inv -> {
              inv.<Runnable>getArgument(1).run();
              return true;
            });
    service =
        new IssueImportService(
            jobs, dumps, new IssueSourceMappers(List.of(new TygIssueMapper())), runner, lock);
  }

  private static DataDump file(long id) {
    return DataDump.builder()
        .id(id)
        .source(IssueImportSource.TYG)
        .status(DataDump.Status.UPLOADED)
        .build();
  }

  @Test
  void runsOneJobForEachNewFileOldestFirst() {
    when(dumps.findBySourceAndStatusOrderByCreatedAtAsc(
            IssueImportSource.TYG, DataDump.Status.UPLOADED))
        .thenReturn(List.of(file(7L), file(8L), file(9L)));

    ImportStartedResponseDTO response = service.startImport(IssueImportSource.TYG);

    assertEquals(List.of(101L, 102L, 103L), response.getJobIds());
    assertEquals(
        IssueImportJob.JobStatus.COMPLETED,
        response.getStatus(),
        "the jobs have run when the response comes back");
    assertEquals(List.of(7L), savedJobs.get(0).getDataDumpIds());
    assertEquals(List.of(8L), savedJobs.get(1).getDataDumpIds());
    assertEquals(List.of(9L), savedJobs.get(2).getDataDumpIds());
    savedJobs.forEach(j -> assertEquals(IssueImportSource.TYG, j.getSource()));
    savedJobs.forEach(j -> assertEquals(TygIssueMapper.VERSION, j.getMapperVersion()));
    InOrder order = inOrder(runner);
    order.verify(runner).run(101L);
    order.verify(runner).run(102L);
    order.verify(runner).run(103L);
  }

  @Test
  void noNewFilesIsNotFound() {
    when(dumps.findBySourceAndStatusOrderByCreatedAtAsc(any(), any())).thenReturn(List.of());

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
  void jobsLeftRunningByAnImportThatDiedAMinuteAgoAreFailedAtOnceNotAConflict() {
    // An instance stopped mid-import a minute ago: its lock went with its connection, but its two
    // jobs (one part-way, one waiting its turn) are still RUNNING. No other import holds the lock,
    // so nothing is running: they are failed and their files imported again, with no wait.
    java.time.LocalDateTime now = java.time.LocalDateTime.now();
    IssueImportJob partWay = runningJob(5L, now.minusMinutes(1));
    IssueImportJob waiting = runningJob(6L, now.minusSeconds(5));
    when(jobs.findBySourceAndStatus(IssueImportSource.TYG, IssueImportJob.JobStatus.RUNNING))
        .thenReturn(List.of(partWay, waiting));
    when(dumps.findBySourceAndStatusOrderByCreatedAtAsc(
            IssueImportSource.TYG, DataDump.Status.UPLOADED))
        .thenReturn(List.of(file(5L), file(6L)));

    ImportStartedResponseDTO response = service.startImport(IssueImportSource.TYG);

    assertEquals(IssueImportJob.JobStatus.FAILED, partWay.getStatus());
    assertEquals(IssueImportJob.JobStatus.FAILED, waiting.getStatus());
    assertNotNull(partWay.getCompletedAt());
    assertNotNull(waiting.getCompletedAt());
    assertEquals(2, response.getJobIds().size(), "new jobs import both files again");
    assertEquals(IssueImportJob.JobStatus.COMPLETED, response.getStatus());
  }

  @Test
  void aJobLeftRunningLongAgoIsMarkedFailedAndItsFileImportedAgain() {
    IssueImportJob stuck = runningJob(5L, java.time.LocalDateTime.now().minusHours(3));
    when(jobs.findBySourceAndStatus(IssueImportSource.TYG, IssueImportJob.JobStatus.RUNNING))
        .thenReturn(List.of(stuck));
    // The stopped job's file was never marked done, so it is still a new file.
    when(dumps.findBySourceAndStatusOrderByCreatedAtAsc(
            IssueImportSource.TYG, DataDump.Status.UPLOADED))
        .thenReturn(List.of(file(5L)));

    ImportStartedResponseDTO response = service.startImport(IssueImportSource.TYG);

    assertEquals(IssueImportJob.JobStatus.FAILED, stuck.getStatus());
    assertNotNull(stuck.getCompletedAt());
    assertEquals(1, response.getJobIds().size(), "a new job imports the file again");
    verify(runner).run(response.getJobIds().get(0));
  }

  @Test
  void anImportStartedWhileAnotherHoldsTheLockIsAConflictAndRunsNothing() throws Exception {
    when(lock.runExclusive(eq("import/TYG"), any())).thenReturn(false);

    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> service.startImport(IssueImportSource.TYG));

    assertEquals("an import for TYG is already running", e.getMessage());
    verify(jobs, never()).save(any());
    verify(runner, never()).run(anyLong());
  }

  @Test
  void blrPagesCannotBeImported() {
    assertThrows(
        IllegalArgumentException.class, () -> service.startImport(IssueImportSource.BLR_PAGES));
  }
}
