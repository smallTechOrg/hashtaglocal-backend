package org.smalltech.hashtaglocal_backend.service.import_job;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.springframework.stereotype.Component;

/**
 * BBMP Sahaaya complaints, as the daily scrape saves them: {@code {"items": [...]}}, one item per
 * complaint with the field names of the tech design's Data Mapping table ({@link
 * IssueScrapeService}: track_issue's applicant details, the status, and the geocoded address as
 * latitude/longitude). {@code created_at} is the portal's {@code DD/MM/YYYY HH:MM}, India time.
 * Fields may also sit under {@code data}.
 */
@Component
public class BbmpIssueMapper implements IssueSourceMapper {

  /** BBMP's dates are India time; the importer stores UTC. */
  static final ZoneId PORTAL_ZONE = ZoneId.of("Asia/Kolkata");

  private static final DateTimeFormatter PORTAL_DATE_TIME =
      DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
  private static final DateTimeFormatter PORTAL_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

  /** Raise when this mapping or the dump format it reads changes. */
  static final int VERSION = 1;

  @Override
  public int version() {
    return VERSION;
  }

  @Override
  public IssueImportSource source() {
    return IssueImportSource.BBMP;
  }

  @Override
  public List<JsonNode> records(JsonNode file) {
    JsonNode items = file == null ? null : file.get("items");
    if (items == null || !items.isArray()) {
      throw new IllegalArgumentException("not a BBMP file: no items list");
    }
    List<JsonNode> list = new ArrayList<>();
    items.forEach(list::add);
    return list;
  }

  @Override
  public MappedIssue map(JsonNode record) {
    JsonNode data =
        record.has("data") && record.get("data").isObject() ? record.get("data") : record;
    String trackingId = text(data, "tracking_id");
    if (trackingId == null) {
      throw new IllegalArgumentException("tracking_id missing");
    }
    return new MappedIssue(
        trackingId,
        number(data, "latitude"),
        number(data, "longitude"),
        type(text(data, "category"), text(data, "sub_category")),
        text(data, "description"),
        status(text(data, "status")),
        dateTime(text(data, "created_at")),
        text(data, "media_url"));
  }

  /** Type mapping: BBMP (tech design). */
  static IssueTypeModel type(String category, String subCategory) {
    String cat = category == null ? "" : category.trim().toLowerCase(Locale.ROOT);
    String sub = subCategory == null ? "" : subCategory.trim().toLowerCase(Locale.ROOT);
    if (cat.equals("road maintenance(engg)")) {
      if (sub.equals("potholes")) {
        return IssueTypeModel.POTHOLE;
      }
      if (sub.equals("footpath") || sub.equals("footpath encroachment")) {
        return IssueTypeModel.FOOTPATH;
      }
    }
    if (cat.equals("solid waste (garbage) related")) {
      return IssueTypeModel.WASTE;
    }
    if (cat.equals("sanitation")) {
      return IssueTypeModel.HYGIENE;
    }
    return IssueTypeModel.OTHER;
  }

  /** OPEN → OPEN, CLOSED → RESOLVED (tech design, Data Mapping). */
  static IssueStatusModel status(String status) {
    if (status == null) {
      throw new IllegalArgumentException("status missing");
    }
    return switch (status.trim().toUpperCase(Locale.ROOT)) {
      case "OPEN" -> IssueStatusModel.OPEN;
      case "CLOSED" -> IssueStatusModel.RESOLVED;
      default -> throw new IllegalArgumentException("unknown status: " + status);
    };
  }

  /**
   * The portal's {@code DD/MM/YYYY HH:MM} or {@code DD/MM/YYYY} (India time), an ISO-8601 time, or
   * an ISO date (midnight); returned in UTC, as the importer stores it.
   */
  static LocalDateTime dateTime(String value) {
    if (value == null) {
      return null;
    }
    String v = value.trim();
    try {
      return LocalDateTime.parse(v, PORTAL_DATE_TIME)
          .atZone(PORTAL_ZONE)
          .withZoneSameInstant(ZoneOffset.UTC)
          .toLocalDateTime();
    } catch (DateTimeParseException ignored) {
      // not the portal's date and time
    }
    try {
      return LocalDate.parse(v, PORTAL_DATE)
          .atStartOfDay(PORTAL_ZONE)
          .withZoneSameInstant(ZoneOffset.UTC)
          .toLocalDateTime();
    } catch (DateTimeParseException ignored) {
      // not the portal's date
    }
    try {
      return LocalDateTime.ofInstant(Instant.parse(v), ZoneOffset.UTC);
    } catch (DateTimeParseException ignored) {
      // not an instant with Z
    }
    try {
      return OffsetDateTime.parse(v).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    } catch (DateTimeParseException ignored) {
      // no offset
    }
    try {
      return LocalDateTime.parse(v);
    } catch (DateTimeParseException ignored) {
      // no time
    }
    try {
      return LocalDate.parse(v).atStartOfDay();
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("created_at is not a date: " + value);
    }
  }

  private static String text(JsonNode data, String field) {
    JsonNode node = data.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    String value = node.asText().trim();
    // The portal shows "--" for an empty field.
    return value.isEmpty() || value.equals("--") ? null : value;
  }

  private static Double number(JsonNode data, String field) {
    JsonNode node = data.get(field);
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
