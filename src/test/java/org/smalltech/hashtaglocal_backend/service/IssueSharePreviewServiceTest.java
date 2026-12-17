package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.IssueActionApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.MediaTypeModel;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;

@ExtendWith(MockitoExtension.class)
class IssueSharePreviewServiceTest {

  @Mock private IssueRepository issueRepository;
  @Mock private IssueActionRepository issueActionRepository;
  @Mock private GCSService gcsService;

  private IssueSharePreviewService service;

  @BeforeEach
  void setUp() {
    service = new IssueSharePreviewService(issueRepository, issueActionRepository, gcsService);
  }

  private static IssueEntity issue(
      long id, IssueTypeModel type, IssueStatusModel status, String description, Location loc) {
    IssueEntity issue = new IssueEntity();
    issue.setId(id);
    issue.setType(type);
    issue.setStatus(status);
    issue.setDescription(description);
    issue.setLocation(loc);
    return issue;
  }

  private static Location place(String name, String hashtag) {
    Locality locality = new Locality();
    locality.setHashtag(hashtag);
    Location location = new Location();
    location.setName(name);
    location.setLocality(locality);
    return location;
  }

  private static IssueActionEntity actionWith(MediaTypeModel type, String url, LocalDateTime at) {
    MediaEntity media = new MediaEntity();
    media.setType(type);
    media.setUrl(url);
    media.setCreatedAt(at);
    IssueActionEntity action = new IssueActionEntity();
    action.setMedia(media);
    return action;
  }

  @Test
  void titleUsesTypeAndPlaceName() {
    IssueEntity issue =
        issue(
            7,
            IssueTypeModel.POTHOLE,
            IssueStatusModel.OPEN,
            "x",
            place("Koramangala", "#bengaluru"));
    assertThat(IssueSharePreviewService.title(issue)).isEqualTo("Pothole in Koramangala");
  }

  @Test
  void titleFallsBackToHashtagThenToId() {
    IssueEntity noName =
        issue(7, IssueTypeModel.OTHER, IssueStatusModel.OPEN, "x", place(" ", "#bengaluru"));
    assertThat(IssueSharePreviewService.title(noName)).isEqualTo("Civic issue in bengaluru");

    IssueEntity noPlace = issue(8, IssueTypeModel.WASTE, IssueStatusModel.OPEN, "x", null);
    assertThat(IssueSharePreviewService.title(noPlace)).isEqualTo("Waste #8");
  }

  @Test
  void descriptionAddsStatusAndStaysWithin160Characters() {
    String longText = "Garbage piled up near the bus stop ".repeat(20);
    IssueEntity issue =
        issue(
            7,
            IssueTypeModel.WASTE,
            IssueStatusModel.RESOLVED,
            longText,
            place("Indiranagar", null));

    String description = IssueSharePreviewService.description(issue);

    assertThat(description).hasSizeLessThanOrEqualTo(160);
    assertThat(description).contains("…");
    assertThat(description)
        .endsWith(" Status: Resolved. Photos, updates and community votes on #local.");
  }

  @Test
  void descriptionHasStandInWhenIssueHasNone() {
    IssueEntity issue =
        issue(7, IssueTypeModel.POTHOLE, IssueStatusModel.OPEN, "  ", place("HSR Layout", null));
    assertThat(IssueSharePreviewService.description(issue))
        .startsWith("Pothole in HSR Layout reported by the community. Status: Open.");
  }

  @Test
  void hiddenIssuesHaveNoPreviewAndNoPhoto() {
    for (IssueStatusModel hidden : List.of(IssueStatusModel.ONHOLD, IssueStatusModel.REJECTED)) {
      IssueEntity issue = issue(9, IssueTypeModel.POTHOLE, hidden, "x", null);
      when(issueRepository.findById(9L)).thenReturn(Optional.of(issue));

      assertThat(service.preview(9)).isEmpty();
      assertThat(service.photoUrl(9)).isEmpty();
    }
    verify(issueActionRepository, never())
        .findByIssueWithMediaAndApprovalStatusIn(any(), anyList());
  }

  @Test
  void missingIssueHasNoPreview() {
    when(issueRepository.findById(404L)).thenReturn(Optional.empty());
    assertThat(service.preview(404)).isEmpty();
  }

  @Test
  void photoIsTheEarliestPublicPhotoFreshlySigned() {
    IssueEntity issue = issue(5, IssueTypeModel.WASTE, IssueStatusModel.OPEN, "x", null);
    when(issueRepository.findById(5L)).thenReturn(Optional.of(issue));
    LocalDateTime now = LocalDateTime.of(2026, 12, 17, 10, 0);
    when(issueActionRepository.findByIssueWithMediaAndApprovalStatusIn(
            eq(issue),
            eq(
                List.of(
                    IssueActionApprovalStatus.APPROVED, IssueActionApprovalStatus.NOT_REQUIRED))))
        .thenReturn(
            List.of(
                actionWith(MediaTypeModel.PHOTO, "gs://b/image/later.jpg", now.plusDays(1)),
                actionWith(MediaTypeModel.VIDEO, "gs://b/image/video.mp4", now.minusDays(1)),
                actionWith(MediaTypeModel.PHOTO, "gs://b/image/first.jpg", now)));
    when(gcsService.generateOptimisedUrl("gs://b/image/first.jpg"))
        .thenReturn("https://signed/first");

    assertThat(service.photoUrl(5)).contains("https://signed/first");
    assertThat(service.preview(5)).hasValueSatisfying(p -> assertThat(p.hasPhoto()).isTrue());
  }

  @Test
  void issueWithoutPhotoHasNoPhotoUrl() {
    IssueEntity issue = issue(6, IssueTypeModel.WASTE, IssueStatusModel.OPEN, "x", null);
    when(issueRepository.findById(6L)).thenReturn(Optional.of(issue));
    when(issueActionRepository.findByIssueWithMediaAndApprovalStatusIn(eq(issue), anyList()))
        .thenReturn(List.of());

    assertThat(service.photoUrl(6)).isEmpty();
    assertThat(service.preview(6)).hasValueSatisfying(p -> assertThat(p.hasPhoto()).isFalse());
  }
}
