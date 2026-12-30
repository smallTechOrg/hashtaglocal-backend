package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus.ImportStatus;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.springframework.stereotype.Component;

/**
 * Runs one import job over its file (tech design, Part 3 loop): read the file from GCS, import each
 * record, count the results, then mark the job COMPLETED and the file IMPORTED. If the file cannot
 * be read, the job is FAILED and the file IMPORT_FAILED.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IssueImportJobRunner {

  /** Imported issues older than this are not imported (and not shown). */
  static final int IMPORT_MONTHS = 6;

  private final IssueImportJobRepository jobRepository;
  private final DataDumpRepository dataDumpRepository;
  private final IssueSourceMappers mappers;
  private final IssueRecordImporter recordImporter;
  private final GCSService gcsService;
  private final ObjectMapper objectMapper;

  public void run(Long jobId) {
    IssueImportJob job = jobRepository.findById(jobId).orElseThrow();
    DataDump dump = dataDumpRepository.findById(job.getDataDumpIds().get(0)).orElseThrow();
    job.setStartedAt(LocalDateTime.now());
    try {
      IssueSourceMapper mapper = mappers.forSource(job.getSource());
      JsonNode file = objectMapper.readTree(gcsService.readObject(dump.getGcsUrl()));
      List<JsonNode> records = mapper.records(file);
      job.setTotalCount(records.size());
      job = jobRepository.save(job);

      LocalDateTime importSince = LocalDateTime.now().minusMonths(IMPORT_MONTHS);
      for (JsonNode record : records) {
        ImportStatus result = recordImporter.importRecord(job, mapper, record, importSince);
        switch (result) {
          case SUCCESS -> job.setSuccessCount(job.getSuccessCount() + 1);
          case UPDATED -> job.setUpdatedCount(job.getUpdatedCount() + 1);
          case SKIPPED -> job.setSkippedCount(job.getSkippedCount() + 1);
          case FAILED -> job.setFailureCount(job.getFailureCount() + 1);
        }
        job = jobRepository.save(job);
      }
      job.setStatus(IssueImportJob.JobStatus.COMPLETED);
      dump.setStatus(DataDump.Status.IMPORTED);
    } catch (Exception e) {
      log.error("[IMPORT] job {} ({} dump {}) failed", jobId, job.getSource(), dump.getId(), e);
      job.setStatus(IssueImportJob.JobStatus.FAILED);
      dump.setStatus(DataDump.Status.IMPORT_FAILED);
    }
    job.setCompletedAt(LocalDateTime.now());
    jobRepository.save(job);
    dataDumpRepository.save(dump);
    log.info(
        "[IMPORT] job {} {}: {} records, {} added, {} updated, {} skipped, {} failed",
        jobId,
        job.getStatus(),
        job.getTotalCount(),
        job.getSuccessCount(),
        job.getUpdatedCount(),
        job.getSkippedCount(),
        job.getFailureCount());
  }
}
