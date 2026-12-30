package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;

/** Reads one platform's dump file and converts its records into our issue format. */
public interface IssueSourceMapper {

  IssueImportSource source();

  /**
   * This mapper's version, saved on every job it runs. Raise it whenever the mapping or the dump
   * format it reads changes, so each run shows which mapping it used.
   */
  int version();

  /**
   * The records in a dump file.
   *
   * @throws IllegalArgumentException when the file is not in this platform's format
   */
  List<JsonNode> records(JsonNode file);

  /**
   * Converts one record.
   *
   * @throws IllegalArgumentException when the record cannot be converted (the reason is the
   *     message)
   */
  MappedIssue map(JsonNode record);
}
