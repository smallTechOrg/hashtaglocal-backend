package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.ImportedIssue;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus.ImportStatus;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.IssueActionApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.IssueActionModel;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.MediaTypeModel;
import org.smalltech.hashtaglocal_backend.repository.ImportedIssueRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportStatusRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.LocationRepository;
import org.smalltech.hashtaglocal_backend.repository.MediaRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.smalltech.hashtaglocal_backend.util.LocationUtil;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

/**
 * Imports one platform record (tech design, Part 3: "Change each issue into our format", "Add new
 * issues, change old ones"), in its own transaction so one bad record does not undo the others.
 * Each record gets an issue_import_status row with its result:
 *
 * <ul>
 *   <li>FAILED: the record cannot be converted (no id, unknown status, bad number or date).
 *   <li>SKIPPED: no date, older than 6 months, no location, outside our localities, or imported
 *       before with nothing changed since.
 *   <li>UPDATED: imported before and the record changed. The issue's status follows the platform
 *       only when the platform changed its status since the last import, and never over a REJECTED
 *       or ONHOLD set on our side. Nothing else on the issue changes, so our users' changes stay.
 *   <li>SUCCESS: a new issue, with no user, its location and locality, and the platform's photo.
 * </ul>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IssueRecordImporter {

  static final int DESCRIPTION_MAX = 1000;

  /** Statuses set on our side (by an admin) that a platform's status never replaces. */
  static final Set<IssueStatusModel> KEPT_STATUSES =
      EnumSet.of(IssueStatusModel.REJECTED, IssueStatusModel.ONHOLD);

  private static final ObjectMapper JSON = new ObjectMapper();
  static final int ERROR_MAX = 2000;

  private final ImportedIssueRepository importedIssueRepository;
  private final IssueImportStatusRepository importStatusRepository;
  private final IssueRepository issueRepository;
  private final LocationRepository locationRepository;
  private final LocalityRepository localityRepository;
  private final MediaRepository mediaRepository;
  private final IssueActionRepository issueActionRepository;
  private final GCSService gcsService;
  private final RestTemplate restTemplate;

  /**
   * @param importSince records the platform dates before this are skipped (6 months)
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public ImportStatus importRecord(
      IssueImportJob job, IssueSourceMapper mapper, JsonNode record, LocalDateTime importSince) {
    IssueImportSource source = mapper.source();
    IssueImportStatus status =
        IssueImportStatus.builder()
            .job(job)
            .source(source)
            .sourceIssueId("(unknown)")
            .sourcePayload(record.toString())
            .build();
    try {
      MappedIssue issue = mapper.map(record);
      status.setSourceIssueId(issue.sourceIssueId());
      status.setSourceCreatedAt(issue.createdAt());
      apply(status, mapper, issue, record, importSince);
    } catch (IllegalArgumentException e) {
      result(status, ImportStatus.FAILED, e.getMessage());
    }
    status.setUpdatedAt(LocalDateTime.now());
    importStatusRepository.save(status);
    return status.getImportStatus();
  }

  private void apply(
      IssueImportStatus status,
      IssueSourceMapper mapper,
      MappedIssue mapped,
      JsonNode record,
      LocalDateTime importSince) {
    IssueImportSource source = mapper.source();
    if (mapped.createdAt() == null) {
      result(status, ImportStatus.SKIPPED, "no date");
      return;
    }
    if (mapped.createdAt().isBefore(importSince)) {
      result(status, ImportStatus.SKIPPED, "older than 6 months");
      return;
    }

    Optional<ImportedIssue> existing =
        importedIssueRepository.findBySourceAndSourceIssueId(source, mapped.sourceIssueId());
    if (existing.isPresent() && existing.get().getIssue() != null) {
      update(status, mapper, mapped, record, existing.get());
      return;
    }

    if (mapped.lat() == null || mapped.lng() == null) {
      result(status, ImportStatus.SKIPPED, "no location");
      return;
    }
    Optional<Locality> locality =
        localityRepository.findContainingLocality(mapped.lat(), mapped.lng());
    if (locality.isEmpty()) {
      result(status, ImportStatus.SKIPPED, "outside our localities");
      return;
    }

    IssueEntity issue = createIssue(source, mapped, locality.get());
    ImportedIssue imported =
        existing.orElseGet(
            () ->
                ImportedIssue.builder()
                    .source(source)
                    .sourceIssueId(mapped.sourceIssueId())
                    .build());
    imported.setData(record.toString());
    imported.setIssue(issue);
    importedIssueRepository.save(imported);
    status.setIssue(issue);
    result(status, ImportStatus.SUCCESS, null);

    if (mapped.photoUrl() != null) {
      try {
        status.setStoredMediaPath(copyPhoto(source, mapped, issue));
      } catch (Exception e) {
        // The issue is kept without its photo; the reason is on the record's result.
        log.warn(
            "[IMPORT] {} {}: photo not copied: {}", source, mapped.sourceIssueId(), e.getMessage());
        status.setErrorMessage(truncate("photo not copied: " + e.getMessage(), ERROR_MAX));
      }
    }
  }

  /** A record imported before: see the class doc for what changes. */
  private void update(
      IssueImportStatus status,
      IssueSourceMapper mapper,
      MappedIssue mapped,
      JsonNode record,
      ImportedIssue imported) {
    IssueEntity issue = imported.getIssue();
    status.setIssue(issue);
    if (record.equals(readJson(imported.getData()))) {
      result(status, ImportStatus.SKIPPED, "no change since the last import");
      return;
    }
    IssueStatusModel platformBefore = platformStatus(mapper, imported.getData());
    imported.setData(record.toString());
    importedIssueRepository.save(imported);

    String note = null;
    if (platformBefore != mapped.status()) {
      if (KEPT_STATUSES.contains(issue.getStatus())) {
        note = "kept our status " + issue.getStatus();
      } else if (issue.getStatus() != mapped.status()) {
        issue.setStatus(mapped.status());
        issue.setUpdatedAt(LocalDateTime.now());
        issueRepository.save(issue);
      }
    }
    result(status, ImportStatus.UPDATED, note);
  }

  /**
   * The record saved last time, or null when it can't be read. Compared as JSON, not as text:
   * Postgres jsonb stores it with its own key order and spacing.
   */
  private static JsonNode readJson(String data) {
    if (data == null) {
      return null;
    }
    try {
      return JSON.readTree(data);
    } catch (Exception e) {
      return null;
    }
  }

  /** The platform's status in the record saved last time, or null when it can't be read. */
  private static IssueStatusModel platformStatus(IssueSourceMapper mapper, String data) {
    JsonNode old = readJson(data);
    if (old == null) {
      return null;
    }
    try {
      return mapper.map(old).status();
    } catch (Exception e) {
      return null;
    }
  }

  private IssueEntity createIssue(IssueImportSource source, MappedIssue mapped, Locality locality) {
    Location location =
        locationRepository.save(
            Location.builder()
                .point(LocationUtil.createPoint(mapped.lat(), mapped.lng()))
                .locality(locality)
                .name(locality.getName())
                .metaData(Map.of("source", source.name()))
                .build());
    return issueRepository.save(
        IssueEntity.builder()
            .type(mapped.type())
            .status(mapped.status())
            .description(truncate(mapped.description(), DESCRIPTION_MAX))
            .createdAt(mapped.createdAt())
            .updatedAt(mapped.createdAt())
            .location(location)
            .source(source)
            .build());
  }

  /** Copies the platform's photo to GCS and adds it to the issue, as the report's media. */
  private String copyPhoto(IssueImportSource source, MappedIssue mapped, IssueEntity issue) {
    ResponseEntity<byte[]> response =
        restTemplate.exchange(
            mapped.photoUrl(), HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), byte[].class);
    if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
      throw new IllegalStateException("download failed: " + response.getStatusCode());
    }
    String contentType =
        response.getHeaders().getContentType() != null
            ? response.getHeaders().getContentType().toString()
            : "application/octet-stream";
    String objectName =
        "issues/" + source.name() + "/" + mapped.sourceIssueId().replaceAll("[^A-Za-z0-9-]", "-");
    String gcsPath = gcsService.uploadObject(objectName, response.getBody(), contentType);

    MediaEntity media =
        mediaRepository.save(
            MediaEntity.builder()
                .type(MediaTypeModel.PHOTO)
                .url(gcsPath)
                .location(issue.getLocation())
                .createdAt(issue.getCreatedAt())
                .build());
    // A REPORT action owns the media. Imported issues are already live: approval NOT_REQUIRED.
    issueActionRepository.save(
        IssueActionEntity.builder()
            .issueEntity(issue)
            .action(IssueActionModel.REPORT)
            .approvalStatus(IssueActionApprovalStatus.NOT_REQUIRED)
            .media(media)
            .createdAt(issue.getCreatedAt())
            .build());
    return gcsPath;
  }

  private static void result(IssueImportStatus status, ImportStatus result, String reason) {
    status.setImportStatus(result);
    status.setErrorMessage(truncate(reason, ERROR_MAX));
  }

  private static String truncate(String value, int max) {
    return value == null || value.length() <= max ? value : value.substring(0, max);
  }
}
