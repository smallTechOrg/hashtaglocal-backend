package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.dto.DataDumpDTO;
import org.smalltech.hashtaglocal_backend.dto.DumpUploadUrlResponseDTO;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.infra.storage.SignedUrlGenerator;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Part 1 (TYG upload) and Part 2 (scraped file) dumps. */
class DataDumpServiceTest {

  private DataDumpRepository dumps;
  private IssueImportJobRepository jobs;
  private GCSService gcs;
  private SignedUrlGenerator signer;
  private DataDumpService service;

  @BeforeEach
  void setUp() {
    dumps = mock(DataDumpRepository.class);
    jobs = mock(IssueImportJobRepository.class);
    gcs = mock(GCSService.class);
    signer = mock(SignedUrlGenerator.class);
    when(dumps.save(any()))
        .thenAnswer(
            inv -> {
              DataDump dump = inv.getArgument(0);
              if (dump.getId() == null) {
                dump.setId(9L);
              }
              return dump;
            });
    when(gcs.bucketName()).thenReturn("bucket");
    when(gcs.gsPath(anyString())).thenAnswer(inv -> "gs://bucket/" + inv.getArgument(0));
    service =
        new DataDumpService(
            dumps,
            jobs,
            new IssueSourceMappers(List.of(new TygIssueMapper(), new BbmpIssueMapper())),
            gcs,
            signer,
            new ObjectMapper());
  }

  @Test
  void anUploadLinkSavesTheDumpAsUploading() throws Exception {
    when(signer.generatePutUrl(eq("bucket"), anyString(), eq("application/json")))
        .thenReturn(new URL("https://storage.googleapis.com/signed"));

    DumpUploadUrlResponseDTO response =
        service.createUploadUrl(IssueImportSource.TYG, "tyg-open-data.json");

    assertEquals(9L, response.getDumpId());
    assertEquals("https://storage.googleapis.com/signed", response.getUploadUrl());
    assertTrue(response.getGcsUrl().startsWith("gs://bucket/dumps/TYG/"));
    assertTrue(response.getGcsUrl().endsWith("-9.json"));
  }

  @Test
  void onlyJsonFilesCanBeUploaded() {
    assertThrows(
        IllegalArgumentException.class,
        () -> service.createUploadUrl(IssueImportSource.TYG, "tyg.csv"));
    verify(dumps, never()).save(any());
  }

  @Test
  void blrPagesHasNoDumps() {
    assertThrows(
        IllegalArgumentException.class,
        () -> service.createUploadUrl(IssueImportSource.BLR_PAGES, "x.json"));
  }

  @Test
  void markingTheUploadDoneCountsTheRecordsAndSetsUploaded() {
    DataDump dump = uploading();
    when(gcs.exists(dump.getGcsUrl())).thenReturn(true);
    when(gcs.readObject(dump.getGcsUrl()))
        .thenReturn("{\"records\": [{}, {}, {}]}".getBytes(StandardCharsets.UTF_8));

    DataDumpDTO result = service.markUploaded(9L);

    assertEquals(DataDump.Status.UPLOADED, result.getStatus());
    assertEquals(3, result.getObjectCount());
  }

  @Test
  void markingAMissingDumpIsNotFound() {
    when(dumps.findById(9L)).thenReturn(Optional.empty());
    ResponseStatusException e =
        assertThrows(ResponseStatusException.class, () -> service.markUploaded(9L));
    assertEquals(HttpStatus.NOT_FOUND, e.getStatusCode());
  }

  @Test
  void markingADumpThatIsNotUploadingIsAConflict() {
    DataDump dump = uploading();
    dump.setStatus(DataDump.Status.IMPORTED);
    assertThrows(IllegalStateException.class, () -> service.markUploaded(9L));
  }

  @Test
  void markingBeforeTheFileIsInGcsIsUnprocessable() {
    uploading();
    ResponseStatusException e =
        assertThrows(ResponseStatusException.class, () -> service.markUploaded(9L));
    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, e.getStatusCode());
  }

  @Test
  void aScrapedFileIsSavedAsAnUploadedDump() {
    when(gcs.uploadObject(anyString(), any(), eq("application/json")))
        .thenAnswer(inv -> "gs://bucket/" + inv.getArgument(0));

    DataDump dump = service.saveScrapedDump(IssueImportSource.BBMP, new byte[] {1}, 4);

    assertEquals(DataDump.Status.UPLOADED, dump.getStatus());
    assertEquals(4, dump.getObjectCount());
    assertEquals(IssueImportSource.BBMP, dump.getSource());
    assertTrue(dump.getGcsUrl().startsWith("gs://bucket/dumps/BBMP/"));
  }

  private DataDump uploading() {
    DataDump dump =
        DataDump.builder()
            .id(9L)
            .source(IssueImportSource.TYG)
            .objectType(DataDump.ObjectType.ISSUE)
            .status(DataDump.Status.UPLOADING)
            .gcsUrl("gs://bucket/dumps/TYG/2026-12-21-9.json")
            .build();
    when(dumps.findById(9L)).thenReturn(Optional.of(dump));
    return dump;
  }

  @Test
  void theDumpsListShowsTheJobThatImportedEachDump() {
    DataDump imported =
        DataDump.builder()
            .id(7L)
            .source(IssueImportSource.TYG)
            .type(DataDump.DumpType.FULL)
            .gcsUrl("gs://bucket/tyg/7.json")
            .status(DataDump.Status.IMPORTED)
            .build();
    DataDump fresh =
        DataDump.builder()
            .id(8L)
            .source(IssueImportSource.TYG)
            .status(DataDump.Status.UPLOADED)
            .build();
    when(dumps.findBySourceOrderByCreatedAtDesc(IssueImportSource.TYG))
        .thenReturn(List.of(fresh, imported));
    when(jobs.findBySourceOrderByStartedAtDesc(IssueImportSource.TYG))
        .thenReturn(List.of(IssueImportJob.builder().id(12L).dataDumpIds(List.of(7L)).build()));

    List<DataDumpDTO> list = service.listDumps(IssueImportSource.TYG);

    assertEquals(null, list.get(0).getJobId());
    assertEquals(12L, list.get(1).getJobId());
    assertEquals("gs://bucket/tyg/7.json", list.get(1).getGcsUrl());
    assertEquals(DataDump.DumpType.FULL, list.get(1).getType());
  }
}
