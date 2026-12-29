package org.smalltech.hashtaglocal_backend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.PrecisionModel;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus.ImportStatus;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.mapper.IssueViewMapper;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.DataDumpRepository;
import org.smalltech.hashtaglocal_backend.repository.ImportedIssueRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportStatusRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueImportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;

/**
 * Part 3 (Import data) against the real test database: files are read from "GCS" (in memory), each
 * record is inserted or updated through imported_issues, and every record gets its result.
 */
@SpringBootTest
@ActiveProfiles("test")
class IssueImportIntegrationTest {

  @Autowired private IssueImportService importService;
  @Autowired private IssueImportJobRepository jobRepository;
  @Autowired private IssueImportStatusRepository statusRepository;
  @Autowired private DataDumpRepository dumpRepository;
  @Autowired private IssueRepository issueRepository;
  @Autowired private ImportedIssueRepository importedIssueRepository;
  @Autowired private LocalityRepository localityRepository;
  @Autowired private IssueViewMapper issueViewMapper;
  @Autowired private TransactionTemplate transactions;

  @MockitoBean private GCSService gcs;
  @MockitoBean private RestTemplate restTemplate;

  private final Map<String, byte[]> bucket = new ConcurrentHashMap<>();

  @BeforeEach
  void setUp() {
    when(gcs.readObject(anyString())).thenAnswer(inv -> bucket.get((String) inv.getArgument(0)));
    when(gcs.uploadObject(anyString(), any(), anyString()))
        .thenAnswer(inv -> "gs://local/" + inv.getArgument(0));
    if (localityRepository.findByHashtag("bengaluru-import-test").isEmpty()) {
      GeometryFactory geo = new GeometryFactory(new PrecisionModel(), 4326);
      localityRepository.save(
          Locality.builder()
              .hashtag("bengaluru-import-test")
              .name("Bengaluru (import test)")
              .geoBoundary(
                  geo.createPolygon(
                      new Coordinate[] {
                        new Coordinate(77.30, 12.70),
                        new Coordinate(77.90, 12.70),
                        new Coordinate(77.90, 13.25),
                        new Coordinate(77.30, 13.25),
                        new Coordinate(77.30, 12.70)
                      }))
              .build());
    }
  }

  /**
   * Remove the import rows this test adds. imported_issues points at issues, so other tests that
   * clear the issues table would otherwise fail on that foreign key.
   */
  @AfterEach
  void removeImportRows() {
    importedIssueRepository.deleteAll();
    statusRepository.deleteAll();
    jobRepository.deleteAll();
    dumpRepository.deleteAll();
  }

  @Test
  void theRealTygFileImportsAndReImportsWithoutDuplicates() throws Exception {
    byte[] file = resource("/import-evals/tyg-real.json");
    long issuesBefore = issueRepository.count();

    IssueImportJob first =
        importOnly(IssueImportSource.TYG, "gs://local/dumps/TYG/run1.json", file);
    long created = issueRepository.count() - issuesBefore;

    assertEquals(IssueImportJob.JobStatus.COMPLETED, first.getStatus());
    assertEquals(343, first.getTotalCount(), "every record in the file is counted");
    assertEquals(0, first.getFailureCount(), "every real TYG record can be mapped");
    assertEquals(0, first.getUpdatedCount(), "nothing was imported before");
    assertEquals(343, first.getSuccessCount() + first.getSkippedCount());
    assertEquals((long) first.getSuccessCount(), created, "one new issue per SUCCESS");
    assertEquals(1, first.getMapperVersion(), "the job records the TYG mapper version");
    assertEquals(343, statusRepository.findByJobId(first.getId()).size(), "a result per record");
    for (IssueImportStatus s : statusRepository.findByJobId(first.getId())) {
      if (s.getImportStatus() == ImportStatus.SKIPPED) {
        assertNotNull(s.getErrorMessage(), s.getSourceIssueId() + ": a skip says why");
      }
    }
    assertEquals(
        DataDump.Status.IMPORTED,
        dumpRepository.findById(first.getDataDumpIds().get(0)).orElseThrow().getStatus());

    // The same file again: every issue it created is updated, none is added.
    IssueImportJob second =
        importOnly(IssueImportSource.TYG, "gs://local/dumps/TYG/run2.json", file);

    assertEquals(IssueImportJob.JobStatus.COMPLETED, second.getStatus());
    assertEquals(0, second.getSuccessCount(), "no new issue on re-import");
    assertEquals(first.getSuccessCount(), second.getUpdatedCount());
    assertEquals(first.getSkippedCount(), second.getSkippedCount());
    assertEquals(created, issueRepository.count() - issuesBefore, "no duplicate issues");

    assertEquals(
        created,
        importedIssueRepository.findAll().stream()
            .filter(i -> i.getSource() == IssueImportSource.TYG)
            .count(),
        "one imported_issues row per created issue");
    transactions.executeWithoutResult(
        tx -> {
          for (IssueEntity issue : issuesFrom(IssueImportSource.TYG)) {
            assertEquals(
                "TYG",
                issueViewMapper.map(issue).getIssue().getSource(),
                "the issue shows where it came from");
          }
        });
  }

  @Test
  void bbmpPhotosAreCopiedAndARepeatedComplaintInOneFileIsUpdated() throws Exception {
    String today =
        LocalDateTime.now().minusDays(1).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
    String file =
        """
        {"items": [
          {"tracking_id": "77000001", "status": "OPEN", "category": "Road Maintenance(Engg)",
           "sub_category": "Potholes", "description": "pothole", "created_at": "%1$s",
           "media_url": "https://photos.example/ok.jpg", "latitude": 12.97, "longitude": 77.59},
          {"tracking_id": "77000002", "status": "OPEN", "category": "Sanitation",
           "sub_category": "Road side drains", "description": "drain", "created_at": "%1$s",
           "media_url": "https://photos.example/broken.jpg", "latitude": 12.98, "longitude": 77.60},
          {"tracking_id": "77000003", "status": "OPEN", "category": "Solid Waste (Garbage) Related",
           "sub_category": "Garbage dump", "description": "first", "created_at": "%1$s",
           "latitude": 12.99, "longitude": 77.61},
          {"tracking_id": "77000003", "status": "CLOSED", "category": "Solid Waste (Garbage) Related",
           "sub_category": "Garbage dump", "description": "again", "created_at": "%1$s",
           "latitude": 12.99, "longitude": 77.61}
        ]}
        """
            .formatted(today);
    HttpHeaders jpeg = new HttpHeaders();
    jpeg.setContentType(MediaType.IMAGE_JPEG);
    when(restTemplate.exchange(
            eq("https://photos.example/ok.jpg"), eq(HttpMethod.GET), any(), eq(byte[].class)))
        .thenReturn(new ResponseEntity<>(new byte[] {1, 2, 3}, jpeg, HttpStatus.OK));
    when(restTemplate.exchange(
            eq("https://photos.example/broken.jpg"), eq(HttpMethod.GET), any(), eq(byte[].class)))
        .thenReturn(new ResponseEntity<>(HttpStatus.NOT_FOUND));

    IssueImportJob job =
        importOnly(
            IssueImportSource.BBMP,
            "gs://local/dumps/BBMP/photos.json",
            file.getBytes(StandardCharsets.UTF_8));

    assertEquals(IssueImportJob.JobStatus.COMPLETED, job.getStatus());
    assertEquals(4, job.getTotalCount());
    assertEquals(3, job.getSuccessCount());
    assertEquals(1, job.getUpdatedCount(), "the repeated complaint updates the first one");
    Map<String, IssueImportStatus> results = new ConcurrentHashMap<>();
    statusRepository
        .findByJobId(job.getId())
        .forEach(s -> results.put(s.getSourceIssueId() + "/" + s.getImportStatus(), s));

    IssueImportStatus withPhoto = results.get("77000001/SUCCESS");
    assertNotNull(withPhoto.getStoredMediaPath(), "the photo was copied");
    assertNull(withPhoto.getErrorMessage());
    IssueImportStatus brokenPhoto = results.get("77000002/SUCCESS");
    assertNull(brokenPhoto.getStoredMediaPath());
    assertTrue(
        brokenPhoto.getErrorMessage().startsWith("photo not copied"),
        "the issue is kept, and the result says the photo was not copied");
    assertNotNull(results.get("77000003/UPDATED"));
    assertEquals(
        1,
        importedIssueRepository.findAll().stream()
            .filter(i -> "77000003".equals(i.getSourceIssueId()))
            .count(),
        "one imported_issues row per complaint");
  }

  /** Saves the file as the platform's only new dump, imports it, and waits for its job. */
  private IssueImportJob importOnly(IssueImportSource source, String gcsUrl, byte[] content)
      throws InterruptedException {
    dumpRepository.findAll().stream()
        .filter(d -> d.getSource() == source && d.getStatus() == DataDump.Status.UPLOADED)
        .forEach(
            d -> {
              d.setStatus(DataDump.Status.IMPORTED);
              dumpRepository.save(d);
            });
    bucket.put(gcsUrl, content);
    dumpRepository.save(
        DataDump.builder()
            .source(source)
            .type(DataDump.DumpType.FULL)
            .objectType(DataDump.ObjectType.ISSUE)
            .gcsUrl(gcsUrl)
            .status(DataDump.Status.UPLOADED)
            .build());
    List<Long> ids = importService.startImport(source).getJobIds();
    assertEquals(1, ids.size());
    for (int i = 0; ; i++) {
      IssueImportJob job = jobRepository.findById(ids.get(0)).orElseThrow();
      if (job.getStatus() != IssueImportJob.JobStatus.RUNNING) {
        return job;
      }
      if (i > 2400) {
        throw new IllegalStateException("job " + job.getId() + " still RUNNING");
      }
      Thread.sleep(50);
    }
  }

  private List<IssueEntity> issuesFrom(IssueImportSource source) {
    List<IssueEntity> list = new ArrayList<>();
    issueRepository
        .findAll()
        .forEach(
            i -> {
              if (i.getSource() == source) {
                list.add(i);
              }
            });
    return list;
  }

  private static byte[] resource(String path) throws Exception {
    try (InputStream in = IssueImportIntegrationTest.class.getResourceAsStream(path)) {
      return in.readAllBytes();
    }
  }
}
