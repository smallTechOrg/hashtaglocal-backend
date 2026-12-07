package org.smalltech.hashtaglocal_backend.service.bbmp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.smalltech.hashtaglocal_backend.dto.BbmpReportDraftDTO;
import org.smalltech.hashtaglocal_backend.dto.PortalReportDraftDTO;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.MediaTypeModel;
import org.smalltech.hashtaglocal_backend.model.PortalEnum;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.ai.AiRequest;
import org.springframework.transaction.support.TransactionOperations;

/** The AI draft of a BBMP complaint: photos sent, picks checked against the list, fallbacks. */
class BbmpReportDraftServiceTest {

  private static final String MODEL = "router0/claude-sonnet-5-5";

  private IssueRepository issues;
  private IssueActionRepository actions;
  private AiClient ai;
  private BbmpReportDraftService service;
  private IssueEntity issue;

  @BeforeEach
  void setUp() {
    issues = mock(IssueRepository.class);
    actions = mock(IssueActionRepository.class);
    GCSService gcs = mock(GCSService.class);
    ai = mock(AiClient.class);
    when(gcs.generateOptimisedUrl(any())).thenAnswer(i -> "https://signed/" + i.getArgument(0));

    issue =
        IssueEntity.builder()
            .id(7L)
            .type(IssueTypeModel.POTHOLE)
            .description("Huge pothole near bus stop #12!")
            .build();
    when(issues.findById(7L)).thenReturn(Optional.of(issue));
    when(actions.findByIssueWithMediaAndApprovalStatusIn(any(), anyList()))
        .thenReturn(
            List.of(
                action("later.jpg", MediaTypeModel.PHOTO, 3),
                action("clip.mp4", MediaTypeModel.VIDEO, 0),
                action("first.jpg", MediaTypeModel.PHOTO, 1),
                action("third.jpg", MediaTypeModel.PHOTO, 5)));

    service =
        new BbmpReportDraftService(
            issues,
            actions,
            gcs,
            ai,
            new BbmpCategories(),
            new ObjectMapper(),
            TransactionOperations.withoutTransaction());
  }

  private static IssueActionEntity action(String file, MediaTypeModel type, int minutes) {
    return IssueActionEntity.builder()
        .media(MediaEntity.builder().type(type).url("gs://bucket/" + file).build())
        .createdAt(LocalDateTime.of(2026, 12, 1, 10, minutes))
        .build();
  }

  private void aiAnswers(String json) {
    when(ai.complete(any(AiRequest.class)))
        .thenReturn(Optional.of(new AiClient.AiCompletion(json, MODEL)));
  }

  private AiRequest sentRequest() {
    ArgumentCaptor<AiRequest> request = ArgumentCaptor.forClass(AiRequest.class);
    verify(ai).complete(request.capture());
    return request.getValue();
  }

  @Test
  void picksTheCategoryAndKeepsTheReportersDescription() {
    aiAnswers(
        "{\"category\": \"road maintenance(engg)\", \"sub_category\": \"Potholes\","
            + " \"description\": \"A deep pothole on the road\"}");

    PortalReportDraftDTO result = service.draft(7L);

    assertThat(result.getPortal()).isEqualTo(PortalEnum.SMARTONEBLR);
    BbmpReportDraftDTO draft = result.getDraft();
    assertThat(draft.getCategory()).isEqualTo("Road Maintenance(Engg)");
    assertThat(draft.getSubCategory()).isEqualTo("Potholes");
    // The reporter's own words, cleaned for the portal; the AI's description is not needed.
    assertThat(draft.getDescription()).isEqualTo("Huge pothole near bus stop");
  }

  @Test
  void sendsTheOldestTwoPhotosAndTheIssueAsData() {
    aiAnswers("{\"category\": \"Road Maintenance(Engg)\", \"sub_category\": \"Potholes\"}");

    service.draft(7L);

    AiRequest request = sentRequest();
    assertThat(request.imageUrls())
        .containsExactly(
            "https://signed/gs://bucket/first.jpg", "https://signed/gs://bucket/later.jpg");
    assertThat(request.prompt())
        .contains("<issue_type>pothole</issue_type>")
        .contains("Huge pothole near bus stop #12!");
    assertThat(request.system()).contains("Road Maintenance(Engg): Potholes |");
  }

  @Test
  void writesTheDescriptionWhenTheIssueHasNone() {
    issue.setDescription("123 !!");
    aiAnswers(
        "{\"category\": \"Solid Waste (Garbage) Related\", \"sub_category\": \"Garbage dump\","
            + " \"description\": \"Garbage dumped on the footpath, 2 bags.\"}");

    BbmpReportDraftDTO draft = service.draft(7L).getDraft();

    assertThat(draft.getCategory()).isEqualTo("Solid Waste (Garbage) Related");
    assertThat(draft.getSubCategory()).isEqualTo("Garbage dump");
    assertThat(draft.getDescription()).isEqualTo("Garbage dumped on the footpath bags");
  }

  @Test
  void aCategoryNotOnThePortalFailsTheDraft() {
    aiAnswers("{\"category\": \"Roads\", \"sub_category\": \"Potholes\"}");

    assertThatThrownBy(() -> service.draft(7L))
        .isInstanceOf(AiProviderException.class)
        .hasMessageContaining("'Roads > Potholes', which is not on the portal");
  }

  @Test
  void aSubCategoryNotOnThePortalFailsTheDraft() {
    aiAnswers("{\"category\": \"Electrical\", \"sub_category\": \"Broken bench\"}");

    assertThatThrownBy(() -> service.draft(7L))
        .isInstanceOf(AiProviderException.class)
        .hasMessageContaining("'Electrical > Broken bench', which is not on the portal");
  }

  @Test
  void anUnreadableAnswerFailsTheDraft() {
    aiAnswers("I think it is a pothole.");

    assertThatThrownBy(() -> service.draft(7L))
        .isInstanceOf(AiProviderException.class)
        .hasMessageContaining("no usable answer");
  }

  @Test
  void whenAiIsOffTheDraftFails() {
    AiProviderException off = AiProviderException.notConfigured();
    when(ai.complete(any(AiRequest.class))).thenThrow(off);

    assertThatThrownBy(() -> service.draft(7L)).isSameAs(off);
  }

  @Test
  void whenTheModelRefusesThePhotosItIsAskedAgainWithout() {
    when(ai.complete(any(AiRequest.class)))
        .thenThrow(new AiProviderException("cannot take images", AiFailure.BAD_REQUEST))
        .thenReturn(
            Optional.of(
                new AiClient.AiCompletion(
                    "{\"category\": \"Road Maintenance(Engg)\", \"sub_category\": \"Potholes\"}",
                    MODEL)));

    assertThat(service.draft(7L).getDraft().getCategory()).isEqualTo("Road Maintenance(Engg)");
    ArgumentCaptor<AiRequest> requests = ArgumentCaptor.forClass(AiRequest.class);
    verify(ai, times(2)).complete(requests.capture());
    assertThat(requests.getAllValues().get(0).hasImages()).isTrue();
    assertThat(requests.getAllValues().get(1).hasImages()).isFalse();
  }

  @Test
  void anUnknownIssueIsRefused() {
    assertThatThrownBy(() -> service.draft(99L))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Issue not found");
  }
}
