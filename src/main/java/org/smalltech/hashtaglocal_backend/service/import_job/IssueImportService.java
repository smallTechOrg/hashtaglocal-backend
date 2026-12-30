package org.smalltech.hashtaglocal_backend.service.import_job;

import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.dto.ImportStartedResponseDTO;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.job.JobLock;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Import data (tech design, API design Part 3): Ops clicks Import TYG. The backend finds all new
 * files for the platform, makes one import job for each, and runs the jobs one after another,
 * oldest file first, inside the request. On Cloud Run a request gets no CPU after its response, so
 * the jobs are not left to run in the background; a TYG file imports in seconds, well within the
 * request timeout. {@link JobLock} keeps two imports of the same platform from running at once.
 */
@Service
@Slf4j
public class IssueImportService {

  /**
   * A running import saves its job after every record. When none of a platform's RUNNING jobs has
   * saved for this long, the import has stopped (for example the backend restarted mid-import).
   */
  static final Duration STUCK_AFTER = Duration.ofMinutes(30);

  private final IssueImportJobRepository jobRepository;
  private final DataDumpRepository dataDumpRepository;
  private final IssueSourceMappers mappers;
  private final IssueImportJobRunner jobRunner;
  private final JobLock lock;

  public IssueImportService(
      IssueImportJobRepository jobRepository,
      DataDumpRepository dataDumpRepository,
      IssueSourceMappers mappers,
      IssueImportJobRunner jobRunner,
      JobLock lock) {
    this.jobRepository = jobRepository;
    this.dataDumpRepository = dataDumpRepository;
    this.mappers = mappers;
    this.jobRunner = jobRunner;
    this.lock = lock;
  }

  /**
   * @throws IllegalArgumentException for a platform that cannot be imported (400)
   * @throws IllegalStateException when an import for the platform is already running (409). An
   *     import that has stopped saving progress (see {@link #STUCK_AFTER}) is not running: its jobs
   *     are marked FAILED and their files are imported again by this call.
   * @throws ResponseStatusException 404 when the platform has no new files; 503 when the database
   *     cannot be reached to take the lock
   * @return the jobs once they have all run: COMPLETED when every job completed, else FAILED
   */
  public ImportStartedResponseDTO startImport(IssueImportSource source) {
    int mapperVersion = mappers.forSource(source).version();
    AtomicReference<ImportStartedResponseDTO> result = new AtomicReference<>();
    boolean ran;
    try {
      ran =
          lock.runExclusive("import/" + source, () -> result.set(runImport(source, mapperVersion)));
    } catch (SQLException e) {
      throw new ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE, "the database cannot be reached", e);
    }
    if (!ran) {
      throw new IllegalStateException("an import for " + source + " is already running");
    }
    return result.get();
  }

  private ImportStartedResponseDTO runImport(IssueImportSource source, int mapperVersion) {
    failStuckImport(source);
    List<DataDump> files =
        dataDumpRepository.findBySourceAndStatusOrderByCreatedAtAsc(
            source, DataDump.Status.UPLOADED);
    if (files.isEmpty()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no new files for " + source);
    }

    List<Long> jobIds = new ArrayList<>();
    for (DataDump file : files) {
      IssueImportJob job =
          jobRepository.save(
              IssueImportJob.builder()
                  .source(source)
                  .status(IssueImportJob.JobStatus.RUNNING)
                  .startedAt(LocalDateTime.now())
                  .dataDumpIds(List.of(file.getId()))
                  .mapperVersion(mapperVersion)
                  .build());
      jobIds.add(job.getId());
    }
    log.info("[IMPORT] {} import started: {} files, jobs {}", source, files.size(), jobIds);

    jobIds.forEach(this::runSafely);

    boolean allCompleted =
        jobRepository.findAllById(jobIds).stream()
            .allMatch(j -> j.getStatus() == IssueImportJob.JobStatus.COMPLETED);
    return ImportStartedResponseDTO.builder()
        .jobIds(jobIds)
        .status(allCompleted ? IssueImportJob.JobStatus.COMPLETED : IssueImportJob.JobStatus.FAILED)
        .build();
  }

  /**
   * Refuses while an import for the platform is alive; marks the jobs of a stopped one FAILED. A
   * stopped job's file was never marked IMPORTED or IMPORT_FAILED, so it is still UPLOADED and this
   * import picks it up again (records already imported are updated, not duplicated).
   */
  private void failStuckImport(IssueImportSource source) {
    List<IssueImportJob> running =
        jobRepository.findBySourceAndStatus(source, IssueImportJob.JobStatus.RUNNING);
    if (running.isEmpty()) {
      return;
    }
    LocalDateTime now = LocalDateTime.now();
    LocalDateTime aliveSince = now.minus(STUCK_AFTER);
    boolean alive =
        running.stream()
            .anyMatch(j -> j.getUpdatedAt() != null && j.getUpdatedAt().isAfter(aliveSince));
    if (alive) {
      throw new IllegalStateException("an import for " + source + " is already running");
    }
    for (IssueImportJob job : running) {
      job.setStatus(IssueImportJob.JobStatus.FAILED);
      job.setCompletedAt(now);
      jobRepository.save(job);
    }
    log.warn(
        "[IMPORT] {} import had stopped (no progress for {} min): jobs {} marked FAILED",
        source,
        STUCK_AFTER.toMinutes(),
        running.stream().map(IssueImportJob::getId).toList());
  }

  private void runSafely(Long jobId) {
    try {
      jobRunner.run(jobId);
    } catch (Exception e) {
      log.error("[IMPORT] job {} could not run", jobId, e);
    }
  }
}
