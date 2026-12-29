package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;

/** Data Mapping and Type mapping for Track Your Garbage (tech design). */
class TygIssueMapperTest {

  private final ObjectMapper json = new ObjectMapper();
  private final TygIssueMapper mapper = new TygIssueMapper();

  private JsonNode read(String text) throws Exception {
    return json.readTree(text);
  }

  @Test
  void mapsARecord() throws Exception {
    MappedIssue issue =
        mapper.map(
            read(
                """
                {"report_id": "TYG-12", "latitude": 12.97, "longitude": "77.59",
                 "waste_types": ["Overflowing bin", "Plastic waste"],
                 "area": "Indiranagar", "pincode": "560038",
                 "status": "waiting", "date_reported": "2026-11-02"}
                """));

    assertEquals("TYG-12", issue.sourceIssueId());
    assertEquals(12.97, issue.lat());
    assertEquals(77.59, issue.lng());
    assertEquals(IssueTypeModel.WASTE, issue.type());
    assertEquals("Overflowing bin, Plastic waste at Indiranagar, 560038", issue.description());
    assertEquals(IssueStatusModel.OPEN, issue.status());
    assertEquals(LocalDateTime.of(2026, 11, 2, 0, 0), issue.createdAt());
    assertNull(issue.photoUrl());
  }

  @Test
  void statusCleanedIsResolved() {
    assertEquals(IssueStatusModel.RESOLVED, TygIssueMapper.status("cleaned"));
    assertEquals(IssueStatusModel.OPEN, TygIssueMapper.status("Waiting"));
    assertThrows(IllegalArgumentException.class, () -> TygIssueMapper.status("unknown"));
  }

  @Test
  void typeFollowsTheTypeMapping() {
    assertEquals(IssueTypeModel.POLLUTION, TygIssueMapper.type(List.of("Burnt waste")));
    assertEquals(IssueTypeModel.HYGIENE, TygIssueMapper.type(List.of("Blocked drain")));
    assertEquals(IssueTypeModel.HYGIENE, TygIssueMapper.type(List.of("Dead animal")));
    assertEquals(IssueTypeModel.OTHER, TygIssueMapper.type(List.of("Other")));
  }

  @org.junit.jupiter.params.ParameterizedTest(name = "{0} -> {1}")
  @org.junit.jupiter.params.provider.CsvSource({
    "Open dumping, WASTE",
    "Plastic waste, WASTE",
    "Overflowing bin, WASTE",
    "Construction debris, WASTE",
    "Food or market waste, WASTE",
    "Garden or tree waste, WASTE",
    "Bulky waste, WASTE",
    "Dumping on an empty plot, WASTE",
    "Garbage not collected from door, WASTE",
    "Burnt waste, POLLUTION",
    "Blocked drain, HYGIENE",
    "Sewage or stagnant water, HYGIENE",
    "Dead animal, HYGIENE",
    "Hazardous or medical waste, HYGIENE",
    "Other, OTHER"
  })
  void everyValueInTheDocsTypeTableMaps(String wasteType, IssueTypeModel expected) {
    assertEquals(expected, TygIssueMapper.type(List.of(wasteType)));
  }

  @Test
  void aDateThatIsNotADateCannotBeMapped() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            mapper.map(
                read(
                    "{\"report_id\": \"TYG-2\", \"status\": \"waiting\","
                        + " \"date_reported\": \"12/04/2026\"}")));
  }

  @Test
  void aLocationThatIsNotANumberCannotBeMapped() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            mapper.map(
                read(
                    "{\"report_id\": \"TYG-3\", \"status\": \"waiting\", \"latitude\": \"north\","
                        + " \"longitude\": 77.5}")));
  }

  @Test
  void typeIsTheFirstKnownValueAndUnknownValuesAreIgnored() {
    assertEquals(
        IssueTypeModel.WASTE,
        TygIssueMapper.type(List.of("Other: broken glass", "Bulky waste (furniture", "tyres)")));
    assertEquals(
        IssueTypeModel.POLLUTION, TygIssueMapper.type(List.of("Burnt waste", "Open dumping")));
  }

  @Test
  void typeIsOtherWhenNoValueIsKnown() {
    assertEquals(IssueTypeModel.OTHER, TygIssueMapper.type(List.of("Something new")));
    assertEquals(IssueTypeModel.OTHER, TygIssueMapper.type(List.of()));
  }

  @Test
  void aRecordWithoutLocationHasNoPoint() throws Exception {
    MappedIssue issue =
        mapper.map(read("{\"report_id\": \"TYG-1\", \"status\": \"waiting\", \"latitude\": \"\"}"));
    assertNull(issue.lat());
    assertNull(issue.lng());
  }

  @Test
  void aRecordWithoutReportIdCannotBeMapped() throws Exception {
    assertThrows(
        IllegalArgumentException.class, () -> mapper.map(read("{\"status\": \"waiting\"}")));
  }

  @Test
  void recordsAreTheFilesRecordsList() throws Exception {
    assertEquals(2, mapper.records(read("{\"records\": [{}, {}]}")).size());
    assertThrows(IllegalArgumentException.class, () -> mapper.records(read("{\"items\": []}")));
  }
}
