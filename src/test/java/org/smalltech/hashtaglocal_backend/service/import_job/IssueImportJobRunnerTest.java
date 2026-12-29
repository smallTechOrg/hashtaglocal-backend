package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus.ImportStatus;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;

/** Part 3 loop: read the file, import each record, count the results, mark job and file done. */
class IssueImportJobRunnerTest {

  private static final String GCS = "gs://bucket/dumps/TYG/2026-12-21-9.json";

  private IssueImportJobRepository jobs;
  private DataDumpRepository dumps;
  private IssueRecordImporter recordImporter;
  private GCSService gcs;
  private IssueImportJobRunner runner;
  private IssueImportJob job;
  private DataDump dump;

  @BeforeEach
  void setUp() {
    jobs = mock(IssueImportJobRepository.class);
    dumps = mock(DataDumpRepository.class);
    recordImporter = mock(IssueRecordImporter.class);
    gcs = mock(GCSService.class);
    runner =
        new IssueImportJobRunner(
            jobs,
            dumps,
            new IssueSourceMappers(List.of(new TygIssueMapper(), new BbmpIssueMapper())),
            recordImporter,
            gcs,
            new ObjectMapper());
    job =
        IssueImportJob.builder()
            .id(1L)
            .source(IssueImportSource.TYG)
            .status(IssueImportJob.JobStatus.RUNNING)
            .dataDumpIds(List.of(9L))
            .build();
    dump =
        DataDump.builder()
            .id(9L)
            .source(IssueImportSource.TYG)
            .status(DataDump.Status.UPLOADED)
            .gcsUrl(GCS)
            .build();
    when(jobs.findById(1L)).thenReturn(Optional.of(job));
    when(jobs.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(dumps.findById(9L)).thenReturn(Optional.of(dump));
  }

  @Test
  void countsEachResultAndMarksTheJobCompletedAndTheFileImported() {
    when(gcs.readObject(GCS))
        .thenReturn(
            "{\"records\": [{\"n\":1}, {\"n\":2}, {\"n\":3}, {\"n\":4}, {\"n\":5}]}"
                .getBytes(StandardCharsets.UTF_8));
    when(recordImporter.importRecord(any(), any(), any(), any()))
        .thenReturn(
            ImportStatus.SUCCESS,
            ImportStatus.SUCCESS,
            ImportStatus.UPDATED,
            ImportStatus.SKIPPED,
            ImportStatus.FAILED);

    runner.run(1L);

    assertEquals(5, job.getTotalCount());
    assertEquals(2, job.getSuccessCount());
    assertEquals(1, job.getUpdatedCount());
    assertEquals(1, job.getSkippedCount());
    assertEquals(1, job.getFailureCount());
    assertEquals(IssueImportJob.JobStatus.COMPLETED, job.getStatus());
    assertNotNull(job.getCompletedAt());
    assertEquals(DataDump.Status.IMPORTED, dump.getStatus());
    verify(dumps).save(dump);
  }

  @Test
  void aFileThatCannotBeReadFailsTheJobAndTheFile() {
    when(gcs.readObject(GCS)).thenReturn("not json".getBytes(StandardCharsets.UTF_8));

    runner.run(1L);

    assertEquals(IssueImportJob.JobStatus.FAILED, job.getStatus());
    assertNotNull(job.getCompletedAt());
    assertEquals(DataDump.Status.IMPORT_FAILED, dump.getStatus());
    verify(recordImporter, never()).importRecord(any(), any(), any(), any());
    verify(dumps).save(dump);
  }

  @Test
  void anEmptyFileCompletesWithNothingImported() {
    when(gcs.readObject(GCS)).thenReturn("{\"records\": []}".getBytes(StandardCharsets.UTF_8));

    runner.run(1L);

    assertEquals(IssueImportJob.JobStatus.COMPLETED, job.getStatus());
    assertEquals(0, job.getTotalCount());
    assertEquals(DataDump.Status.IMPORTED, dump.getStatus());
    verify(recordImporter, never()).importRecord(any(), any(), any(), any());
  }

  @Test
  void aFileInAnotherPlatformsFormatFailsTheJobAndTheFile() {
    // Valid JSON, but a BBMP file ("items") in a TYG job, which needs "records".
    when(gcs.readObject(GCS)).thenReturn("{\"items\": [{}]}".getBytes(StandardCharsets.UTF_8));

    runner.run(1L);

    assertEquals(IssueImportJob.JobStatus.FAILED, job.getStatus());
    assertEquals(DataDump.Status.IMPORT_FAILED, dump.getStatus());
    verify(recordImporter, never()).importRecord(any(), any(), any(), any());
  }

  @Test
  void anUnexpectedErrorPartWayFailsTheJobAndKeepsTheCountsSoFar() {
    when(gcs.readObject(GCS))
        .thenReturn("{\"records\": [{\"n\":1}, {\"n\":2}]}".getBytes(StandardCharsets.UTF_8));
    when(recordImporter.importRecord(any(), any(), any(), any()))
        .thenReturn(ImportStatus.SUCCESS)
        .thenThrow(new IllegalStateException("database down"));

    runner.run(1L);

    assertEquals(IssueImportJob.JobStatus.FAILED, job.getStatus());
    assertEquals(2, job.getTotalCount());
    assertEquals(1, job.getSuccessCount());
    assertNotNull(job.getCompletedAt());
    assertEquals(DataDump.Status.IMPORT_FAILED, dump.getStatus());
  }
}
