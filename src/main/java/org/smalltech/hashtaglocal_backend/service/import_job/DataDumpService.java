package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Dumps: the platform files kept in GCS, grouped by platform (tech design, API design Parts 1 and
 * 2). A file is kept at {@code dumps/{source}/{yyyy-MM-dd}-{dumpId}.json} in the app's bucket.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DataDumpService {

  static final String JSON = "application/json";

  private final DataDumpRepository dataDumpRepository;
  private final IssueImportJobRepository jobRepository;
  private final IssueSourceMappers mappers;
  private final GCSService gcsService;
  private final SignedUrlGenerator signedUrlGenerator;
  private final ObjectMapper objectMapper;

  /**
   * Ask for an upload link: saves the dump as UPLOADING and returns a signed GCS PUT link. Only
   * JSON files are taken. The PUT must send {@code Content-Type: application/json}.
   */
  @Transactional
  public DumpUploadUrlResponseDTO createUploadUrl(IssueImportSource source, String fileName) {
    mappers.forSource(source);
    if (fileName == null || !fileName.trim().toLowerCase(Locale.ROOT).endsWith(".json")) {
      throw new IllegalArgumentException("only .json files can be uploaded");
    }
    DataDump dump = newDump(source);
    String objectName = objectName(source, dump.getId());
    dump.setGcsUrl(gcsService.gsPath(objectName));
    String uploadUrl =
        signedUrlGenerator.generatePutUrl(gcsService.bucketName(), objectName, JSON).toString();
    log.info("[IMPORT] upload link for {} dump {} ({})", source, dump.getId(), fileName);
    return DumpUploadUrlResponseDTO.builder()
        .dumpId(dump.getId())
        .uploadUrl(uploadUrl)
        .gcsUrl(dump.getGcsUrl())
        .build();
  }

  /**
   * Mark the upload as done: checks the file is in GCS and is the platform's format, counts its
   * records and sets the dump to UPLOADED.
   */
  @Transactional
  public DataDumpDTO markUploaded(Long dumpId) {
    DataDump dump =
        dataDumpRepository
            .findById(dumpId)
            .orElseThrow(
                () ->
                    new ResponseStatusException(HttpStatus.NOT_FOUND, "dump not found: " + dumpId));
    if (dump.getStatus() != DataDump.Status.UPLOADING) {
      throw new IllegalStateException(
          "dump " + dumpId + " is " + dump.getStatus() + ", not UPLOADING");
    }
    if (!gcsService.exists(dump.getGcsUrl())) {
      throw new ResponseStatusException(
          HttpStatus.UNPROCESSABLE_ENTITY, "the file of dump " + dumpId + " is not in GCS yet");
    }
    int count = countRecords(dump.getSource(), gcsService.readObject(dump.getGcsUrl()));
    dump.setObjectCount(count);
    dump.setStatus(DataDump.Status.UPLOADED);
    log.info("[IMPORT] {} dump {} uploaded: {} records", dump.getSource(), dumpId, count);
    return DataDumpDTO.of(dataDumpRepository.save(dump));
  }

  /**
   * See the dumps: a platform's files, newest first. Each dump carries the job that imported it
   * (found through the job's data_dump_ids), so Ops can open that job.
   */
  @Transactional(readOnly = true)
  public List<DataDumpDTO> listDumps(IssueImportSource source) {
    mappers.forSource(source);
    Map<Long, Long> jobByDump = new HashMap<>();
    // Newest job first, so a dump that was imported twice points at its latest job.
    for (IssueImportJob job : jobRepository.findBySourceOrderByStartedAtDesc(source)) {
      if (job.getDataDumpIds() == null) continue;
      job.getDataDumpIds().forEach(id -> jobByDump.putIfAbsent(id, job.getId()));
    }
    return dataDumpRepository.findBySourceOrderByCreatedAtDesc(source).stream()
        .map(d -> DataDumpDTO.of(d, jobByDump.get(d.getId())))
        .toList();
  }

  /** Saves a scraped file in GCS as an UPLOADED dump (API design, Part 2). */
  @Transactional
  public DataDump saveScrapedDump(IssueImportSource source, byte[] file, int recordCount) {
    DataDump dump = newDump(source);
    String gcsUrl = gcsService.uploadObject(objectName(source, dump.getId()), file, JSON);
    dump.setGcsUrl(gcsUrl);
    dump.setObjectCount(recordCount);
    dump.setStatus(DataDump.Status.UPLOADED);
    return dataDumpRepository.save(dump);
  }

  private DataDump newDump(IssueImportSource source) {
    // gcs_url needs the id, so the row is saved first and its path set in the same transaction.
    return dataDumpRepository.save(
        DataDump.builder()
            .source(source)
            .objectType(DataDump.ObjectType.ISSUE)
            .status(DataDump.Status.UPLOADING)
            .gcsUrl("")
            .build());
  }

  private int countRecords(IssueImportSource source, byte[] file) {
    JsonNode json;
    try {
      json = objectMapper.readTree(file);
    } catch (IOException e) {
      throw new IllegalArgumentException("the file is not valid JSON");
    }
    return mappers.forSource(source).records(json).size();
  }

  static String objectName(IssueImportSource source, Long dumpId) {
    return "dumps/" + source.name() + "/" + LocalDate.now() + "-" + dumpId + ".json";
  }
}
