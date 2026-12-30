package org.smalltech.hashtaglocal_backend.controller;

import jakarta.validation.Valid;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.dto.DataDumpDTO;
import org.smalltech.hashtaglocal_backend.dto.DumpUploadUrlRequestDTO;
import org.smalltech.hashtaglocal_backend.dto.DumpUploadUrlResponseDTO;
import org.smalltech.hashtaglocal_backend.dto.ImportPlatformDTO;
import org.smalltech.hashtaglocal_backend.dto.ImportStartedResponseDTO;
import org.smalltech.hashtaglocal_backend.dto.IssueImportStatusDTO;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.exception.ApiErrorResponse;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportStatusRepository;
import org.smalltech.hashtaglocal_backend.service.import_job.DataDumpService;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueImportService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Issue importer, admin only (tech design, API design Parts 1 and 3). */
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class IssueImportController {

  private final IssueImportJobRepository jobRepository;
  private final IssueImportStatusRepository statusRepository;
  private final DataDumpService dataDumpService;
  private final IssueImportService issueImportService;

  /** The platforms the importer reads, so the Ops page doesn't keep its own list. */
  @GetMapping("/issues/import/platforms")
  public List<ImportPlatformDTO> platforms() {
    return Arrays.stream(IssueImportSource.values())
        .filter(IssueImportSource::isImportable)
        .map(ImportPlatformDTO::of)
        .toList();
  }

  /**
   * The importer's 404 / 422 errors (no new files, file not in GCS yet, unknown job) carry their
   * reason in the same body as the other API errors, so the Ops page can show it. Spring's default
   * body leaves the reason out.
   */
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ApiErrorResponse> handleStatus(ResponseStatusException ex) {
    String message = ex.getReason() != null ? ex.getReason() : ex.getStatusCode().toString();
    HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
    String type = status != null ? status.name() : String.valueOf(ex.getStatusCode().value());
    return ResponseEntity.status(ex.getStatusCode())
        .body(
            ApiErrorResponse.builder()
                .error(
                    ApiErrorResponse.ErrorEnvelope.builder()
                        .message(message)
                        .errors(
                            List.of(
                                ApiErrorResponse.ApiError.builder()
                                    .type(type)
                                    .message(message)
                                    .build()))
                        .build())
                .build());
  }

  /** Part 1: ask for an upload link. */
  @PostMapping("/issues/import/dumps/upload-url")
  public DumpUploadUrlResponseDTO uploadUrl(@Valid @RequestBody DumpUploadUrlRequestDTO request) {
    return dataDumpService.createUploadUrl(request.getSource(), request.getFileName());
  }

  /** Part 1: mark the upload as done. */
  @PostMapping("/issues/import/dumps/{dumpId}/uploaded")
  public DataDumpDTO uploaded(@PathVariable Long dumpId) {
    return dataDumpService.markUploaded(dumpId);
  }

  /** Part 3: see the dumps of a platform. */
  @GetMapping("/issues/import/dumps/{source}")
  public List<DataDumpDTO> dumps(@PathVariable IssueImportSource source) {
    return dataDumpService.listDumps(source);
  }

  /** Part 3: import all new files of a platform (the Import TYG button). */
  @PostMapping("/issues/import/dumps/{source}/import")
  public ResponseEntity<ImportStartedResponseDTO> importDumps(
      @PathVariable IssueImportSource source) {
    // The jobs run inside this request (no CPU after the response on Cloud Run): 200 when done.
    return ResponseEntity.ok(issueImportService.startImport(source));
  }

  /** Access pattern "find all import jobs for a platform": the runs of a platform, newest first. */
  @GetMapping("/issues/import/jobs/{source}")
  public List<IssueImportJob> jobs(@PathVariable IssueImportSource source) {
    return jobRepository.findBySourceOrderByStartedAtDesc(source);
  }

  /** Part 3: see a job's status and counts. */
  @GetMapping("/issues/import/{jobId}")
  public IssueImportJob getJob(@PathVariable Long jobId) {
    return jobRepository
        .findById(jobId)
        .orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "job not found: " + jobId));
  }

  /** Part 3: see what happened to each issue. */
  @GetMapping("/issues/import/{jobId}/status")
  public List<IssueImportStatusDTO> getStatuses(@PathVariable Long jobId) {
    return statusRepository.findByJobId(jobId).stream().map(IssueImportStatusDTO::of).toList();
  }
}
