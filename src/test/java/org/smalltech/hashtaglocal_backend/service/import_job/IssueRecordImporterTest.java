package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.smalltech.hashtaglocal_backend.entity.ImportedIssue;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus.ImportStatus;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.repository.ImportedIssueRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportStatusRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.LocationRepository;
import org.smalltech.hashtaglocal_backend.repository.MediaRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.springframework.web.client.RestTemplate;

/** Part 3: add new issues, change old ones, and record each record's result. */
class IssueRecordImporterTest {

  private static final LocalDateTime SINCE = LocalDateTime.of(2026, 6, 21, 0, 0);

  private final ObjectMapper json = new ObjectMapper();
  private final TygIssueMapper mapper = new TygIssueMapper();
  private final IssueImportJob job = IssueImportJob.builder().id(5L).build();

  private ImportedIssueRepository importedIssues;
  private IssueImportStatusRepository statuses;
  private IssueRepository issues;
  private LocationRepository locations;
  private LocalityRepository localities;
  private IssueRecordImporter importer;

  @BeforeEach
  void setUp() {
    importedIssues = mock(ImportedIssueRepository.class);
    statuses = mock(IssueImportStatusRepository.class);
    issues = mock(IssueRepository.class);
    locations = mock(LocationRepository.class);
    localities = mock(LocalityRepository.class);
    when(issues.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(locations.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(importedIssues.findBySourceAndSourceIssueId(any(), any())).thenReturn(Optional.empty());
    importer =
        new IssueRecordImporter(
            importedIssues,
            statuses,
            issues,
            locations,
            localities,
            mock(MediaRepository.class),
            mock(IssueActionRepository.class),
            mock(GCSService.class),
            mock(RestTemplate.class));
  }

  private JsonNode record(String status, String date, String lat) throws Exception {
    return json.readTree(
        """
        {"report_id": "TYG-7", "latitude": %s, "longitude": 77.6,
         "waste_types": ["Open dumping"], "area": "HSR", "pincode": "560102",
         "status": "%s", "date_reported": "%s"}
        """
            .formatted(lat, status, date));
  }

  private IssueImportStatus savedStatus() {
    ArgumentCaptor<IssueImportStatus> captor = ArgumentCaptor.forClass(IssueImportStatus.class);
    verify(statuses).save(captor.capture());
    return captor.getValue();
  }

  @Test
  void aNewRecordBecomesAnIssueWithItsSource() throws Exception {
    Locality hsr = Locality.builder().id(3L).name("HSR Layout").build();
    when(localities.findContainingLocality(anyDouble(), anyDouble())).thenReturn(Optional.of(hsr));

    ImportStatus result =
        importer.importRecord(job, mapper, record("waiting", "2026-11-02", "12.9"), SINCE);

    assertEquals(ImportStatus.SUCCESS, result);
    ArgumentCaptor<IssueEntity> issue = ArgumentCaptor.forClass(IssueEntity.class);
    verify(issues).save(issue.capture());
    assertEquals(IssueImportSource.TYG, issue.getValue().getSource());
    assertEquals(IssueTypeModel.WASTE, issue.getValue().getType());
    assertEquals(IssueStatusModel.OPEN, issue.getValue().getStatus());
    assertEquals(LocalDateTime.of(2026, 11, 2, 0, 0), issue.getValue().getCreatedAt());
    assertNull(issue.getValue().getUserEntity());
    assertSame(hsr, issue.getValue().getLocation().getLocality());

    ArgumentCaptor<ImportedIssue> imported = ArgumentCaptor.forClass(ImportedIssue.class);
    verify(importedIssues).save(imported.capture());
    assertEquals(IssueImportSource.TYG, imported.getValue().getSource());
    assertEquals("TYG-7", imported.getValue().getSourceIssueId());
    assertSame(issue.getValue(), imported.getValue().getIssue());

    IssueImportStatus status = savedStatus();
    assertEquals(ImportStatus.SUCCESS, status.getImportStatus());
    assertEquals("TYG-7", status.getSourceIssueId());
    assertSame(job, status.getJob());
  }

  @Test
  void anImportedRecordOnlyChangesTheIssueStatus() throws Exception {
    IssueEntity existing =
        IssueEntity.builder()
            .id(40L)
            .status(IssueStatusModel.OPEN)
            .type(IssueTypeModel.POTHOLE)
            .description("edited by our users")
            .location(Location.builder().build())
            .build();
    when(importedIssues.findBySourceAndSourceIssueId(IssueImportSource.TYG, "TYG-7"))
        .thenReturn(
            Optional.of(
                ImportedIssue.builder()
                    .source(IssueImportSource.TYG)
                    .sourceIssueId("TYG-7")
                    .issue(existing)
                    .build()));

    ImportStatus result =
        importer.importRecord(job, mapper, record("cleaned", "2026-11-02", "12.9"), SINCE);

    assertEquals(ImportStatus.UPDATED, result);
    assertEquals(IssueStatusModel.RESOLVED, existing.getStatus());
    assertEquals(IssueTypeModel.POTHOLE, existing.getType());
    assertEquals("edited by our users", existing.getDescription());
    verify(locations, never()).save(any());
    assertEquals(ImportStatus.UPDATED, savedStatus().getImportStatus());
  }

  private IssueEntity importedBefore(IssueStatusModel ours, JsonNode lastRecord) {
    IssueEntity existing =
        IssueEntity.builder()
            .id(41L)
            .status(ours)
            .type(IssueTypeModel.WASTE)
            .location(Location.builder().build())
            .build();
    when(importedIssues.findBySourceAndSourceIssueId(IssueImportSource.TYG, "TYG-7"))
        .thenReturn(
            Optional.of(
                ImportedIssue.builder()
                    .source(IssueImportSource.TYG)
                    .sourceIssueId("TYG-7")
                    .data(lastRecord.toString())
                    .issue(existing)
                    .build()));
    return existing;
  }

  @Test
  void aRecordWithNoChangeSinceTheLastImportIsSkippedAndChangesNothing() throws Exception {
    JsonNode same = record("waiting", "2026-11-02", "12.9");
    importedBefore(IssueStatusModel.OPEN, same);

    ImportStatus result = importer.importRecord(job, mapper, same, SINCE);

    assertEquals(ImportStatus.SKIPPED, result);
    assertEquals("no change since the last import", savedStatus().getErrorMessage());
    verify(issues, never()).save(any());
    verify(importedIssues, never()).save(any());
  }

  @Test
  void anAdminsRejectedOrOnHoldIsNeverReplacedByThePlatform() throws Exception {
    for (IssueStatusModel ours : List.of(IssueStatusModel.REJECTED, IssueStatusModel.ONHOLD)) {
      setUp();
      IssueEntity existing = importedBefore(ours, record("waiting", "2026-11-02", "12.9"));

      ImportStatus result =
          importer.importRecord(job, mapper, record("cleaned", "2026-11-02", "12.9"), SINCE);

      assertEquals(ImportStatus.UPDATED, result, "the record is saved");
      assertEquals(ours, existing.getStatus(), "our status stays");
      assertEquals("kept our status " + ours, savedStatus().getErrorMessage());
      verify(issues, never()).save(any());
    }
  }

  @Test
  void ourStatusStaysWhenThePlatformDidNotChangeItsStatus() throws Exception {
    // Our users resolved it; the platform still lists it as waiting, but another field changed.
    IssueEntity existing =
        importedBefore(IssueStatusModel.RESOLVED, record("waiting", "2026-11-02", "12.9"));

    ImportStatus result =
        importer.importRecord(job, mapper, record("waiting", "2026-11-02", "12.95"), SINCE);

    assertEquals(ImportStatus.UPDATED, result);
    assertEquals(IssueStatusModel.RESOLVED, existing.getStatus());
    verify(issues, never()).save(any());
  }

  @Test
  void aStatusThePlatformChangedIsApplied() throws Exception {
    IssueEntity existing =
        importedBefore(IssueStatusModel.OPEN, record("waiting", "2026-11-02", "12.9"));

    ImportStatus result =
        importer.importRecord(job, mapper, record("cleaned", "2026-11-02", "12.9"), SINCE);

    assertEquals(ImportStatus.UPDATED, result);
    assertEquals(IssueStatusModel.RESOLVED, existing.getStatus());
    assertNull(savedStatus().getErrorMessage());
  }

  @Test
  void aRecordWithoutLocationIsSkipped() throws Exception {
    ImportStatus result =
        importer.importRecord(job, mapper, record("waiting", "2026-11-02", "null"), SINCE);

    assertEquals(ImportStatus.SKIPPED, result);
    assertEquals("no location", savedStatus().getErrorMessage());
    verify(issues, never()).save(any());
  }

  @Test
  void aRecordOlderThanSixMonthsIsSkipped() throws Exception {
    ImportStatus result =
        importer.importRecord(job, mapper, record("waiting", "2026-01-10", "12.9"), SINCE);

    assertEquals(ImportStatus.SKIPPED, result);
    assertEquals("older than 6 months", savedStatus().getErrorMessage());
    verify(issues, never()).save(any());
  }

  @Test
  void aRecordOutsideOurLocalitiesIsSkipped() throws Exception {
    when(localities.findContainingLocality(anyDouble(), anyDouble())).thenReturn(Optional.empty());

    ImportStatus result =
        importer.importRecord(job, mapper, record("waiting", "2026-11-02", "28.6"), SINCE);

    assertEquals(ImportStatus.SKIPPED, result);
    assertEquals("outside our localities", savedStatus().getErrorMessage());
    verify(issues, never()).save(any());
  }

  @Test
  void aRecordThatCannotBeMappedFails() throws Exception {
    ImportStatus result =
        importer.importRecord(job, mapper, record("lost", "2026-11-02", "12.9"), SINCE);

    assertEquals(ImportStatus.FAILED, result);
    IssueImportStatus status = savedStatus();
    assertEquals("unknown status: lost", status.getErrorMessage());
    assertTrue(status.getSourcePayload().contains("TYG-7"));
    verify(issues, never()).save(any());
  }
}
