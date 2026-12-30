package org.smalltech.hashtaglocal_backend.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.IssueActionApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.IssueActionModel;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.MediaTypeModel;
import org.smalltech.hashtaglocal_backend.util.LocationUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Access pattern "Find issues to show on web and mobile" (tech design): our own issues as before,
 * imported issues only for 6 months and only with a photo (those without one are stored, not
 * shown).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class IssueRepositoryImportedIssuesTest {

  private static final LocalDateTime SINCE = LocalDateTime.of(2026, 2, 1, 0, 0);
  private static final double LAT = 12.9716;
  private static final double LNG = 77.5946;

  @Autowired private IssueRepository issueRepository;
  @Autowired private LocationRepository locationRepository;
  @Autowired private LocalityRepository localityRepository;
  @Autowired private MediaRepository mediaRepository;
  @Autowired private IssueActionRepository issueActionRepository;

  private final LocalDateTime now = LocalDateTime.now();
  private final LocalDateTime importedSince = now.minusMonths(6);
  private Long ownOld;
  private Long importedOld;
  private Long importedRecent;
  private Long importedRecentNoPhoto;

  @BeforeEach
  void setUp() {
    Locality locality =
        localityRepository.save(
            Locality.builder().hashtag("#ImportTest").name("Import Test").build());
    Location location =
        locationRepository.save(
            Location.builder()
                .point(LocationUtil.createPoint(LAT, LNG))
                .locality(locality)
                .name("Import Test")
                .metaData(Map.of())
                .build());
    LocalDateTime eightMonthsAgo = now.minusMonths(8);
    ownOld = save(location, null, eightMonthsAgo);
    importedOld = save(location, IssueImportSource.TYG, eightMonthsAgo);
    importedRecent = save(location, IssueImportSource.TYG, now.minusMonths(1));
    addPhoto(importedRecent, location);
    importedRecentNoPhoto = save(location, IssueImportSource.TYG, now.minusDays(3));
  }

  /** The photo as the importer adds it: media owned by a REPORT action. */
  private void addPhoto(Long issueId, Location location) {
    MediaEntity media =
        mediaRepository.save(
            MediaEntity.builder()
                .type(MediaTypeModel.PHOTO)
                .url("issues/TYG/test")
                .location(location)
                .createdAt(now)
                .build());
    issueActionRepository.save(
        IssueActionEntity.builder()
            .issueEntity(issueRepository.findById(issueId).orElseThrow())
            .action(IssueActionModel.REPORT)
            .approvalStatus(IssueActionApprovalStatus.NOT_REQUIRED)
            .media(media)
            .createdAt(now)
            .build());
  }

  private Long save(Location location, IssueImportSource source, LocalDateTime createdAt) {
    return issueRepository
        .save(
            IssueEntity.builder()
                .type(IssueTypeModel.WASTE)
                .status(IssueStatusModel.OPEN)
                .description("import test")
                .createdAt(createdAt)
                .updatedAt(createdAt)
                .location(location)
                .source(source)
                .build())
        .getId();
  }

  /** Other tests may leave issues in the shared test database. */
  private boolean createdHere(Long id) {
    return id.equals(ownOld)
        || id.equals(importedOld)
        || id.equals(importedRecent)
        || id.equals(importedRecentNoPhoto);
  }

  @Test
  void theFeedHidesImportedIssuesOlderThanSixMonthsOrWithoutAPhoto() {
    List<Long> ids =
        issueRepository
            .findByStatusInOrOnholdOwnedAndCreatedAtAfterOrderByCreatedAtDesc(
                List.of(IssueStatusModel.OPEN), -1L, SINCE, importedSince)
            .stream()
            .map(IssueEntity::getId)
            .filter(this::createdHere)
            .toList();
    assertEquals(List.of(importedRecent, ownOld), ids);
  }

  @Test
  void theLocalityFeedHidesImportedIssuesOlderThanSixMonthsOrWithoutAPhoto() {
    List<Long> ids =
        issueRepository
            .findByStatusInOrOnholdOwnedAndCreatedAtAfterAndLocalityHashtagOrderByCreatedAtDesc(
                List.of(IssueStatusModel.OPEN), -1L, SINCE, importedSince, "#ImportTest")
            .stream()
            .map(IssueEntity::getId)
            .filter(this::createdHere)
            .toList();
    assertEquals(List.of(importedRecent, ownOld), ids);
  }

  @Test
  void theMapHidesImportedIssuesOlderThanSixMonthsOrWithoutAPhoto() {
    List<Long> ids =
        issueRepository
            .findByStatusInOrOnholdOwnedAndCreatedAtAfterAndWithinRadius(
                List.of("OPEN"), -1L, SINCE, importedSince, LAT, LNG, 100)
            .stream()
            .map(IssueEntity::getId)
            .filter(this::createdHere)
            .toList();
    assertEquals(List.of(importedRecent, ownOld), ids);
  }

  @Test
  void storiesHideImportedIssuesOlderThanSixMonthsOrWithoutAPhoto() {
    List<Long> all =
        issueRepository
            .findByStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
                List.of(IssueStatusModel.OPEN), SINCE, importedSince)
            .stream()
            .map(IssueEntity::getId)
            .filter(this::createdHere)
            .toList();
    assertEquals(List.of(importedRecent, ownOld), all);

    List<Long> inLocality =
        issueRepository
            .findByStatusInAndCreatedAtAfterAndLocalityHashtagOrderByCreatedAtDesc(
                List.of(IssueStatusModel.OPEN), SINCE, importedSince, "#ImportTest")
            .stream()
            .map(IssueEntity::getId)
            .filter(this::createdHere)
            .toList();
    assertEquals(List.of(importedRecent, ownOld), inLocality);
  }

  @Test
  void metricsCountOnlyOurUsersReports() {
    LocalDateTime start = now.minusMonths(9);
    List<Long> reported =
        issueRepository.findReportedBetween(start, now).stream()
            .map(IssueEntity::getId)
            .filter(this::createdHere)
            .toList();
    assertEquals(List.of(ownOld), reported, "imported issues are not 'reported'");

    long before = issueRepository.countReportedBetween(start, now);
    save(
        locationRepository.findAll().get(0),
        IssueImportSource.TYG,
        now.minusDays(1)); // one more imported issue
    assertEquals(before, issueRepository.countReportedBetween(start, now));
  }
}
