package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.springframework.stereotype.Component;

/**
 * Track Your Garbage open-data JSON: {@code {"records": [{report_id, area, pincode, latitude,
 * longitude, waste_types: [...], date_reported, status, ...}]}} (tech design, Integrations and Data
 * Mapping).
 */
@Component
public class TygIssueMapper implements IssueSourceMapper {

  /** Type mapping: TYG (tech design). Keys are lower case. */
  private static final Map<String, IssueTypeModel> TYPES =
      Map.ofEntries(
          Map.entry("open dumping", IssueTypeModel.WASTE),
          Map.entry("plastic waste", IssueTypeModel.WASTE),
          Map.entry("overflowing bin", IssueTypeModel.WASTE),
          Map.entry("construction debris", IssueTypeModel.WASTE),
          Map.entry("food or market waste", IssueTypeModel.WASTE),
          Map.entry("garden or tree waste", IssueTypeModel.WASTE),
          Map.entry("bulky waste", IssueTypeModel.WASTE),
          Map.entry("dumping on an empty plot", IssueTypeModel.WASTE),
          Map.entry("garbage not collected from door", IssueTypeModel.WASTE),
          Map.entry("burnt waste", IssueTypeModel.POLLUTION),
          Map.entry("blocked drain", IssueTypeModel.HYGIENE),
          Map.entry("sewage or stagnant water", IssueTypeModel.HYGIENE),
          Map.entry("dead animal", IssueTypeModel.HYGIENE),
          Map.entry("hazardous or medical waste", IssueTypeModel.HYGIENE),
          Map.entry("other", IssueTypeModel.OTHER));

  /** Raise when this mapping or the dump format it reads changes. */
  static final int VERSION = 1;

  @Override
  public int version() {
    return VERSION;
  }

  @Override
  public IssueImportSource source() {
    return IssueImportSource.TYG;
  }

  @Override
  public List<JsonNode> records(JsonNode file) {
    JsonNode records = file == null ? null : file.get("records");
    if (records == null || !records.isArray()) {
      throw new IllegalArgumentException("not a Track Your Garbage file: no records list");
    }
    List<JsonNode> list = new ArrayList<>();
    records.forEach(list::add);
    return list;
  }

  @Override
  public MappedIssue map(JsonNode record) {
    String reportId = text(record, "report_id");
    if (reportId == null) {
      throw new IllegalArgumentException("report_id missing");
    }
    List<String> wasteTypes = wasteTypes(record);
    return new MappedIssue(
        reportId,
        number(record, "latitude"),
        number(record, "longitude"),
        type(wasteTypes),
        description(wasteTypes, text(record, "area"), text(record, "pincode")),
        status(text(record, "status")),
        date(text(record, "date_reported")),
        null);
  }

  /**
   * The first listed waste type that is in the type mapping; OTHER when none is. A type that
   * contains a comma reaches us split in two ("Bulky waste (furniture", "tyres)"), so a value is
   * matched by its text before " (".
   */
  static IssueTypeModel type(List<String> wasteTypes) {
    for (String value : wasteTypes) {
      int bracket = value.indexOf(" (");
      String name = (bracket >= 0 ? value.substring(0, bracket) : value).trim();
      IssueTypeModel type = TYPES.get(name.toLowerCase(Locale.ROOT));
      if (type != null) {
        return type;
      }
    }
    return IssueTypeModel.OTHER;
  }

  /** "{waste types, comma-separated} at {area}, {pincode}"; empty parts are left out. */
  static String description(List<String> wasteTypes, String area, String pincode) {
    StringBuilder text = new StringBuilder(String.join(", ", wasteTypes));
    List<String> place = new ArrayList<>();
    if (area != null) {
      place.add(area);
    }
    if (pincode != null) {
      place.add(pincode);
    }
    if (!place.isEmpty()) {
      if (!text.isEmpty()) {
        text.append(" at ");
      }
      text.append(String.join(", ", place));
    }
    return text.isEmpty() ? null : text.toString();
  }

  /** waiting → OPEN, cleaned → RESOLVED (tech design, Data Mapping). */
  static IssueStatusModel status(String status) {
    if (status == null) {
      throw new IllegalArgumentException("status missing");
    }
    return switch (status.trim().toLowerCase(Locale.ROOT)) {
      case "waiting" -> IssueStatusModel.OPEN;
      case "cleaned" -> IssueStatusModel.RESOLVED;
      default -> throw new IllegalArgumentException("unknown status: " + status);
    };
  }

  /** date_reported is a date with no time (2026-04-12): the issue is dated midnight. */
  static LocalDateTime date(String dateReported) {
    if (dateReported == null) {
      return null;
    }
    try {
      return LocalDate.parse(dateReported.trim()).atStartOfDay();
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("date_reported is not a date: " + dateReported);
    }
  }

  private static List<String> wasteTypes(JsonNode record) {
    List<String> list = new ArrayList<>();
    JsonNode node = record.get("waste_types");
    if (node != null && node.isArray()) {
      node.forEach(
          v -> {
            if (v.isTextual() && !v.asText().isBlank()) {
              list.add(v.asText().trim());
            }
          });
    }
    return list;
  }

  private static String text(JsonNode record, String field) {
    JsonNode node = record.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    String value = node.asText().trim();
    return value.isEmpty() ? null : value;
  }

  private static Double number(JsonNode record, String field) {
    JsonNode node = record.get(field);
    if (node == null || node.isNull() || (node.isTextual() && node.asText().isBlank())) {
      return null;
    }
    if (node.isNumber()) {
      return node.asDouble();
    }
    try {
      return Double.parseDouble(node.asText().trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(field + " is not a number: " + node.asText());
    }
  }
}
