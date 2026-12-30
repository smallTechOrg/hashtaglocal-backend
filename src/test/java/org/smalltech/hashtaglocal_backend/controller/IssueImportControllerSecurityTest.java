package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.config.SecurityConfig;
import org.smalltech.hashtaglocal_backend.dto.DataDumpDTO;
import org.smalltech.hashtaglocal_backend.dto.DumpUploadUrlResponseDTO;
import org.smalltech.hashtaglocal_backend.dto.ImportStartedResponseDTO;
import org.smalltech.hashtaglocal_backend.entity.DataDump;
import org.smalltech.hashtaglocal_backend.entity.IssueImportJob;
import org.smalltech.hashtaglocal_backend.entity.IssueImportStatus;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.UserRole;
import org.smalltech.hashtaglocal_backend.repository.IssueImportJobRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueImportStatusRepository;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.import_job.DataDumpService;
import org.smalltech.hashtaglocal_backend.service.import_job.IssueImportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

/** The issue importer endpoints are for Ops only (tech design, API design: admin only). */
@WebMvcTest(IssueImportController.class)
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class IssueImportControllerSecurityTest {

  private static final String UPLOAD_URL = "/admin/issues/import/dumps/upload-url";
  private static final String UPLOAD_BODY = "{\"source\":\"TYG\",\"file_name\":\"tyg.json\"}";
  private static final String IMPORT = "/admin/issues/import/dumps/TYG/import";

  @Autowired private MockMvc mvc;
  @MockitoBean private IssueImportJobRepository jobRepository;
  @MockitoBean private IssueImportStatusRepository statusRepository;
  @MockitoBean private DataDumpService dataDumpService;
  @MockitoBean private IssueImportService issueImportService;
  @MockitoBean private UserAuthSessionRepository sessions;

  @BeforeEach
  void setUp() {
    session("admin-token", 1L, UserRole.ADMIN);
    session("user-token", 2L, UserRole.USER);
    when(dataDumpService.createUploadUrl(IssueImportSource.TYG, "tyg.json"))
        .thenReturn(
            DumpUploadUrlResponseDTO.builder()
                .dumpId(9L)
                .uploadUrl("https://signed")
                .gcsUrl("gs://bucket/dumps/TYG/2026-12-21-9.json")
                .build());
    when(issueImportService.startImport(IssueImportSource.TYG))
        .thenReturn(
            ImportStartedResponseDTO.builder()
                .jobIds(List.of(11L, 12L))
                .status(IssueImportJob.JobStatus.COMPLETED)
                .build());
  }

  @Test
  void anonymousCallersAreRejected() throws Exception {
    mvc.perform(post(IMPORT)).andExpect(status().isUnauthorized());
    mvc.perform(get("/admin/issues/import/dumps/TYG")).andExpect(status().isUnauthorized());
    mvc.perform(get("/admin/issues/import/jobs/TYG")).andExpect(status().isUnauthorized());
    verify(issueImportService, never()).startImport(any());
  }

  @Test
  void nonAdminUsersAreForbidden() throws Exception {
    mvc.perform(post(IMPORT).header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post(UPLOAD_URL)
                .header("Authorization", "Bearer user-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPLOAD_BODY))
        .andExpect(status().isForbidden());
    verify(issueImportService, never()).startImport(any());
    verify(dataDumpService, never()).createUploadUrl(any(), any());
  }

  @Test
  void adminsSeeThePlatformsTheImporterReads() throws Exception {
    mvc.perform(get("/admin/issues/import/platforms").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].value").value("TYG"))
        .andExpect(jsonPath("$[0].label").value("Track Your Garbage"))
        .andExpect(jsonPath("$[0].can_upload").value(true));
    mvc.perform(get("/admin/issues/import/platforms").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/admin/issues/import/platforms")).andExpect(status().isUnauthorized());
  }

  @Test
  void adminsGetAnUploadLink() throws Exception {
    mvc.perform(
            post(UPLOAD_URL)
                .header("Authorization", "Bearer admin-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPLOAD_BODY))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.dump_id").value(9))
        .andExpect(jsonPath("$.upload_url").value("https://signed"));
  }

  @Test
  void adminsRunAnImportAndGetItsResult() throws Exception {
    mvc.perform(post(IMPORT).header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.job_ids[0]").value(11))
        .andExpect(jsonPath("$.status").value("COMPLETED"));
  }

  @Test
  void importErrorsCarryTheirReasonForTheOpsPage() throws Exception {
    when(issueImportService.startImport(IssueImportSource.TYG))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "no new files for TYG"));

    mvc.perform(post(IMPORT).header("Authorization", "Bearer admin-token"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.message").value("no new files for TYG"));
  }

  @Test
  void adminsSeeAJobsStatusAndCounts() throws Exception {
    when(jobRepository.findById(11L))
        .thenReturn(
            Optional.of(
                IssueImportJob.builder()
                    .id(11L)
                    .source(IssueImportSource.TYG)
                    .status(IssueImportJob.JobStatus.COMPLETED)
                    .totalCount(5)
                    .successCount(2)
                    .updatedCount(1)
                    .skippedCount(1)
                    .failureCount(1)
                    .build()));

    mvc.perform(get("/admin/issues/import/11").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("COMPLETED"))
        .andExpect(jsonPath("$.total_count").value(5))
        .andExpect(jsonPath("$.success_count").value(2))
        .andExpect(jsonPath("$.updated_count").value(1))
        .andExpect(jsonPath("$.skipped_count").value(1))
        .andExpect(jsonPath("$.failure_count").value(1));
  }

  @Test
  void anUnknownJobIsNotFound() throws Exception {
    when(jobRepository.findById(404L)).thenReturn(Optional.empty());

    mvc.perform(get("/admin/issues/import/404").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.message").value("job not found: 404"));
  }

  @Test
  void adminsSeeWhatHappenedToEachRecord() throws Exception {
    when(statusRepository.findByJobId(11L))
        .thenReturn(
            List.of(
                IssueImportStatus.builder()
                    .sourceIssueId("TYG-1")
                    .importStatus(IssueImportStatus.ImportStatus.SUCCESS)
                    .build(),
                IssueImportStatus.builder()
                    .sourceIssueId("TYG-2")
                    .importStatus(IssueImportStatus.ImportStatus.UPDATED)
                    .build(),
                IssueImportStatus.builder()
                    .sourceIssueId("TYG-3")
                    .importStatus(IssueImportStatus.ImportStatus.SKIPPED)
                    .errorMessage("no location")
                    .build()));

    mvc.perform(get("/admin/issues/import/11/status").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].source_issue_id").value("TYG-1"))
        .andExpect(jsonPath("$[0].import_status").value("SUCCESS"))
        .andExpect(jsonPath("$[1].import_status").value("UPDATED"))
        .andExpect(jsonPath("$[2].import_status").value("SKIPPED"))
        .andExpect(jsonPath("$[2].error_message").value("no location"));
  }

  @Test
  void onlyAdminsMarkAnUploadAsDoneOrSeeJobs() throws Exception {
    mvc.perform(
            post("/admin/issues/import/dumps/9/uploaded")
                .header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/admin/issues/import/11").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/admin/issues/import/11/status").header("Authorization", "Bearer user-token"))
        .andExpect(status().isForbidden());
    verify(dataDumpService, never()).markUploaded(any());
  }

  @Test
  void adminsMarkAnUploadAsDoneAndSeeThePlatformsDumps() throws Exception {
    DataDumpDTO dump = DataDumpDTO.builder().dumpId(9L).status(DataDump.Status.UPLOADED).build();
    when(dataDumpService.markUploaded(9L)).thenReturn(dump);
    when(dataDumpService.listDumps(IssueImportSource.TYG)).thenReturn(List.of(dump));

    mvc.perform(
            post("/admin/issues/import/dumps/9/uploaded")
                .header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UPLOADED"));
    mvc.perform(get("/admin/issues/import/dumps/TYG").header("Authorization", "Bearer admin-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].dump_id").value(9));
  }

  private void session(String token, Long userId, UserRole role) {
    UserEntity user = UserEntity.builder().id(userId).username("u" + userId).role(role).build();
    UserAuthSessionEntity session =
        UserAuthSessionEntity.builder()
            .user(user)
            .accessToken(token)
            .accessTokenExpiryTs(Instant.now().getEpochSecond() + 3600)
            .build();
    when(sessions.findByAccessToken(token)).thenReturn(Optional.of(session));
  }
}
