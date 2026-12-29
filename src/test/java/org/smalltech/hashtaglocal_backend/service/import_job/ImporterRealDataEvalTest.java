package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Evals on real platform data (tech design, Data Mapping and Type mapping tables).
 *
 * <p>Each fixture in {@code import-evals/} is a real dump: the Track Your Garbage open-data file
 * (CC BY 4.0), and BBMP complaints read from the portal through scraper0's track_issue with the
 * address, staff details and complaint text removed. The matching {@code .expected.json} was worked
 * out from the doc's tables by a separate script, not by these mappers, so a mismatch means the
 * mapper and the doc disagree.
 */
class ImporterRealDataEvalTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  static Stream<Arguments> platforms() {
    return Stream.of(
        Arguments.of("tyg-real", new TygIssueMapper()),
        Arguments.of("bbmp-real", new BbmpIssueMapper()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("platforms")
  void everyRealRecordMapsAsTheDocSays(String fixture, IssueSourceMapper mapper) throws Exception {
    JsonNode file = read(fixture + ".json");
    JsonNode expected = read(fixture + ".expected.json");
    List<JsonNode> records = mapper.records(file);
    assertEquals(expected.size(), records.size(), "every record in the file is read");

    List<String> mismatches = new ArrayList<>();
    Map<String, Integer> outcomes = new TreeMap<>();
    for (int i = 0; i < records.size(); i++) {
      JsonNode want = expected.get(i);
      String id = want.path("id").asText("#" + i);
      MappedIssue got;
      try {
        got = mapper.map(records.get(i));
      } catch (IllegalArgumentException e) {
        outcomes.merge("FAILED", 1, Integer::sum);
        if (!"FAILED".equals(want.path("outcome").asText())) {
          mismatches.add(id + ": expected mapped, failed with: " + e.getMessage());
        }
        continue;
      }
      outcomes.merge("MAPPED " + got.type(), 1, Integer::sum);
      if (!"MAPPED".equals(want.path("outcome").asText())) {
        mismatches.add(id + ": expected to fail, mapped as " + got.type());
        continue;
      }
      check(mismatches, id, "sourceIssueId", want.path("id").asText(), got.sourceIssueId());
      check(mismatches, id, "type", want.path("type").asText(), String.valueOf(got.type()));
      check(mismatches, id, "status", want.path("status").asText(), String.valueOf(got.status()));
      check(mismatches, id, "lat", num(want.get("lat")), got.lat());
      check(mismatches, id, "lng", num(want.get("lng")), got.lng());
      check(
          mismatches,
          id,
          "createdAt",
          text(want.get("createdAt")),
          got.createdAt() == null
              ? null
              : got.createdAt().toString().replaceFirst("(T\\d\\d:\\d\\d)$", "$1:00"));
      check(mismatches, id, "photoUrl", text(want.get("photoUrl")), got.photoUrl());
      for (JsonNode part : want.path("descriptionContains")) {
        if (got.description() == null || !got.description().contains(part.asText())) {
          mismatches.add(id + ": description lacks \"" + part.asText() + "\"");
        }
      }
    }
    System.out.printf("[eval %s] %d records: %s%n", fixture, records.size(), outcomes);
    assertTrue(
        mismatches.isEmpty(),
        mismatches.size() + " record(s) disagree with the doc:\n" + String.join("\n", mismatches));
  }

  private static void check(List<String> out, String id, String field, Object want, Object got) {
    if (!Objects.equals(want, got)) {
      out.add(id + ": " + field + " expected " + want + " got " + got);
    }
  }

  private static Double num(JsonNode n) {
    return n == null || n.isNull() ? null : n.asDouble();
  }

  private static String text(JsonNode n) {
    return n == null || n.isNull() ? null : n.asText();
  }

  private static JsonNode read(String name) throws Exception {
    try (InputStream in =
        ImporterRealDataEvalTest.class.getResourceAsStream("/import-evals/" + name)) {
      if (in == null) {
        throw new IllegalStateException("missing fixture import-evals/" + name);
      }
      return JSON.readTree(in);
    }
  }
}
