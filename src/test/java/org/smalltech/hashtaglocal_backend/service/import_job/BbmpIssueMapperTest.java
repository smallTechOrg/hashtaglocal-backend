package org.smalltech.hashtaglocal_backend.service.import_job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;

/** Data Mapping and Type mapping for BBMP Sahaaya (tech design). */
class BbmpIssueMapperTest {

  private final ObjectMapper json = new ObjectMapper();
  private final BbmpIssueMapper mapper = new BbmpIssueMapper();

  private JsonNode read(String text) throws Exception {
    return json.readTree(text);
  }

  @Test
  void mapsAScrapedItem() throws Exception {
    MappedIssue issue =
        mapper.map(
            read(
                """
                {"data": {"tracking_id": "21319804", "latitude": "12.93", "longitude": 77.61,
                 "category": "Road Maintenance(Engg)", "sub_category": "Potholes",
                 "description": "Huge pothole", "status": "CLOSED",
                 "created_at": "2026-11-02T10:15:00Z",
                 "media_url": "https://example.com/p.jpg"}}
                """));

    assertEquals("21319804", issue.sourceIssueId());
    assertEquals(12.93, issue.lat());
    assertEquals(77.61, issue.lng());
    assertEquals(IssueTypeModel.POTHOLE, issue.type());
    assertEquals("Huge pothole", issue.description());
    assertEquals(IssueStatusModel.RESOLVED, issue.status());
    assertEquals(LocalDateTime.of(2026, 11, 2, 10, 15), issue.createdAt());
    assertEquals("https://example.com/p.jpg", issue.photoUrl());
  }

  @Test
  void typeFollowsTheTypeMapping() {
    assertEquals(
        IssueTypeModel.FOOTPATH, BbmpIssueMapper.type("Road Maintenance(Engg)", "Footpath"));
    assertEquals(
        IssueTypeModel.FOOTPATH,
        BbmpIssueMapper.type("Road Maintenance(Engg)", "Footpath encroachment"));
    assertEquals(
        IssueTypeModel.WASTE, BbmpIssueMapper.type("Solid Waste (Garbage) Related", "Anything"));
    assertEquals(IssueTypeModel.HYGIENE, BbmpIssueMapper.type("Sanitation", null));
    assertEquals(IssueTypeModel.OTHER, BbmpIssueMapper.type("Road Maintenance(Engg)", "Signs"));
    assertEquals(IssueTypeModel.OTHER, BbmpIssueMapper.type("Electrical", "Streetlight"));
  }

  @Test
  void statusOpenAndClosed() {
    assertEquals(IssueStatusModel.OPEN, BbmpIssueMapper.status("OPEN"));
    assertEquals(IssueStatusModel.RESOLVED, BbmpIssueMapper.status("closed"));
    assertThrows(IllegalArgumentException.class, () -> BbmpIssueMapper.status("REOPENED"));
  }

  @Test
  void mapsAComplaintAsTheScrapeSavesIt() throws Exception {
    MappedIssue issue =
        mapper.map(
            read(
                """
                {"tracking_id": "21331079", "status": "OPEN",
                 "category": "Solid Waste (Garbage) Related", "sub_category": "Garbage dump",
                 "description": "Garbage on the road", "created_at": "21/12/2026 12:11",
                 "ward": "Jakkur/17", "media_url": "--", "latitude": 13.07, "longitude": 77.6}
                """));

    assertEquals("21331079", issue.sourceIssueId());
    assertEquals(IssueTypeModel.WASTE, issue.type());
    assertEquals(IssueStatusModel.OPEN, issue.status());
    // 12:11 India time is 06:41 UTC, as the importer stores dates.
    assertEquals(LocalDateTime.of(2026, 12, 21, 6, 41), issue.createdAt());
    assertEquals(13.07, issue.lat());
    // The portal's "--" means no photo.
    assertNull(issue.photoUrl());
  }

  @Test
  void thePortalsDateWithoutTimeIsMidnightIndiaTime() {
    assertEquals(LocalDateTime.of(2026, 12, 20, 18, 30), BbmpIssueMapper.dateTime("21/12/2026"));
  }

  @Test
  void aDateWithoutTimeIsMidnight() {
    assertEquals(LocalDateTime.of(2026, 11, 2, 0, 0), BbmpIssueMapper.dateTime("2026-11-02"));
    assertThrows(IllegalArgumentException.class, () -> BbmpIssueMapper.dateTime("yesterday"));
  }

  @Test
  void anItemWithoutTrackingIdCannotBeMapped() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> mapper.map(read("{\"data\": {\"status\": \"OPEN\"}}")));
  }

  @Test
  void recordsAreTheFilesItemsList() throws Exception {
    assertEquals(1, mapper.records(read("{\"items\": [{}]}")).size());
    assertThrows(IllegalArgumentException.class, () -> mapper.records(read("{\"records\": []}")));
  }
}
