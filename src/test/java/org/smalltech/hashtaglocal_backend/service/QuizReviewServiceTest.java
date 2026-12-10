package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectSubReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;
import org.smalltech.hashtaglocal_backend.model.response.AdminQuizData;
import org.smalltech.hashtaglocal_backend.model.response.QueuedQuizCountData;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizPromptRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(MockitoExtension.class)
class QuizReviewServiceTest {

  private static final Long ADMIN_ID = 7L;

  @Mock private QuizRepository quizRepository;
  @Mock private QuizPromptRepository promptRepository;
  @Mock private UserRepository userRepository;
  @Mock private LocalityRepository localityRepository;
  @Mock private QuizGenerationService quizGenerationService;
  @Mock private PlatformTransactionManager transactionManager;

  @InjectMocks private QuizReviewService service;

  private final UserEntity admin = UserEntity.builder().id(ADMIN_ID).build();

  @BeforeEach
  void adminIsKnown() {
    lenient().when(userRepository.getReferenceById(ADMIN_ID)).thenReturn(admin);
  }

  private final Locality portBlair =
      Locality.builder().id(5L).hashtag("portblair").name("Port Blair").build();
  private final Locality kargil =
      Locality.builder().id(3L).hashtag("kargil").name("Kargil").build();

  @Test
  void pendingQuizzesShowThePromptThatWroteThem() {
    QuizEntity generated = quiz(1L, QuizStatus.PENDING);
    // Written by version 1; the list names it after the latest version of the same prompt.
    generated.setQuizPrompt(
        QuizPromptEntity.builder()
            .id(11L)
            .key("promptv1-uuid")
            .name("Old name")
            .version(1)
            .build());
    when(promptRepository.findLatestOfType("GENERATOR"))
        .thenReturn(
            List.of(
                QuizPromptEntity.builder()
                    .id(12L)
                    .key("promptv1-uuid")
                    .name("Promptv1 + UUID")
                    .version(2)
                    .build()));
    QuizEntity handEntered = quiz(2L, QuizStatus.PENDING);
    when(quizRepository.findByStatusOrderByLocality_HashtagAscCreatedAtAsc(QuizStatus.PENDING))
        .thenReturn(List.of(generated, handEntered));

    var pending = service.pending();

    assertEquals("promptv1-uuid", pending.get(0).getQuizPromptKey());
    assertEquals("Promptv1 + UUID", pending.get(0).getQuizPromptName());
    assertNull(pending.get(1).getQuizPromptName());
  }

  @Test
  void approveQueuesOnlyTheRequestedPendingQuizzes() {
    QuizEntity pending = quiz(1L, QuizStatus.PENDING);
    QuizEntity rejected = quiz(2L, QuizStatus.REJECTED);
    when(quizRepository.findAllById(List.of(1L, 2L))).thenReturn(List.of(pending, rejected));

    var approved = service.approve(List.of(1L, 2L), ADMIN_ID);

    assertEquals(1, approved.size());
    assertEquals(QuizStatus.QUEUED, pending.getStatus());
    assertEquals(ADMIN_ID, pending.getReviewedBy().getId());
    assertEquals(QuizStatus.REJECTED, rejected.getStatus());
  }

  @Test
  void rejectStoresReasonNoteAndReviewerThenGeneratesReplacement() {
    QuizEntity pending = quiz(3L, QuizStatus.PENDING);
    when(quizRepository.findById(3L)).thenReturn(Optional.of(pending));

    var rejected =
        service.reject(3L, QuizRejectReason.INACCURATE, null, "  Check the river  ", ADMIN_ID);

    assertEquals(QuizStatus.REJECTED, pending.getStatus());
    assertEquals(QuizRejectReason.INACCURATE, pending.getRejectionReason());
    assertEquals("Check the river", pending.getRejectionNote());
    assertEquals(ADMIN_ID, pending.getReviewedBy().getId());
    assertEquals(QuizStatus.REJECTED, rejected.getStatus());
    // A replacement is generated for the same locality.
    verify(quizGenerationService).generatePendingQuiz(portBlair);
  }

  @Test
  void rejectionIsKeptWhenReplacementGenerationFails() {
    QuizEntity pending = quiz(6L, QuizStatus.PENDING);
    when(quizRepository.findById(6L)).thenReturn(Optional.of(pending));
    when(quizGenerationService.generatePendingQuiz(portBlair)).thenReturn(Optional.empty());

    service.reject(6L, QuizRejectReason.LOW_QUALITY, null, null, ADMIN_ID);

    assertEquals(QuizStatus.REJECTED, pending.getStatus());
    assertEquals(QuizRejectReason.LOW_QUALITY, pending.getRejectionReason());
  }

  @Test
  void replacementIsGeneratedOnlyAfterTheRejectionIsCommitted() {
    QuizEntity pending = quiz(3L, QuizStatus.PENDING);
    when(quizRepository.findById(3L)).thenReturn(Optional.of(pending));

    service.reject(3L, QuizRejectReason.INACCURATE, null, null, ADMIN_ID);

    // The AI calls must not run while the rejection's transaction holds a DB connection.
    InOrder order = inOrder(transactionManager, quizGenerationService);
    order.verify(transactionManager).commit(any());
    order.verify(quizGenerationService).generatePendingQuiz(portBlair);
  }

  @Test
  void rejectSucceedsWhenTheReplacementThrows() {
    QuizEntity pending = quiz(6L, QuizStatus.PENDING);
    when(quizRepository.findById(6L)).thenReturn(Optional.of(pending));
    when(quizGenerationService.generatePendingQuiz(portBlair))
        .thenThrow(new IllegalStateException("boom"));

    var rejected = service.reject(6L, QuizRejectReason.LOW_QUALITY, null, null, ADMIN_ID);

    // The rejection was already committed, so the admin gets it back rather than an error.
    assertEquals(QuizStatus.REJECTED, rejected.getStatus());
    verify(transactionManager).commit(any());
    verify(transactionManager, never()).rollback(any());
  }

  @Test
  void otherReasonWithoutNoteIsRejectedAsBadRequest() {
    DownstreamServiceException error =
        assertThrows(
            DownstreamServiceException.class,
            () -> service.reject(10L, QuizRejectReason.OTHER, null, "   ", ADMIN_ID));

    assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, error.getStatus());
    verify(quizRepository, never()).findById(any());
  }

  @Test
  void onlyPendingQuizzesCanBeRejected() {
    when(quizRepository.findById(4L)).thenReturn(Optional.of(quiz(4L, QuizStatus.QUEUED)));

    assertThrows(
        IllegalStateException.class,
        () -> service.reject(4L, QuizRejectReason.LOW_QUALITY, null, "note", ADMIN_ID));
    verify(quizGenerationService, never()).generatePendingQuiz(any());
  }

  @Test
  void rejectionKeepsTheSubReasonOfItsReason() {
    when(quizRepository.findById(3L)).thenReturn(Optional.of(quiz(3L, QuizStatus.PENDING)));

    var rejected =
        service.reject(
            3L, QuizRejectReason.INACCURATE, QuizRejectSubReason.INACCURATE_ANSWER, null, ADMIN_ID);

    assertEquals(QuizRejectSubReason.INACCURATE_ANSWER, rejected.getRejectionSubReason());
  }

  @Test
  void aSubReasonOfAnotherReasonIsRefused() {
    assertThrows(
        DownstreamServiceException.class,
        () ->
            service.reject(
                3L,
                QuizRejectReason.INACCURATE,
                QuizRejectSubReason.DUPLICATE_QUIZ,
                null,
                ADMIN_ID));
    verify(quizRepository, never()).findById(any());
  }

  @Test
  void rejectedListIsFilteredByHashtagAndReason() {
    QuizEntity inaccurate = quiz(8L, QuizStatus.REJECTED);
    inaccurate.setRejectionReason(QuizRejectReason.INACCURATE);
    QuizEntity lowQuality = quiz(9L, QuizStatus.REJECTED);
    lowQuality.setRejectionReason(QuizRejectReason.LOW_QUALITY);
    when(quizRepository.findByStatus(QuizStatus.REJECTED))
        .thenReturn(List.of(inaccurate, lowQuality));

    assertEquals(2, service.rejected(null, null).size());
    assertEquals(2, service.rejected("PortBlair", null).size());
    assertEquals(0, service.rejected("kargil", null).size());
    assertEquals(1, service.rejected(null, QuizRejectReason.INACCURATE).size());
  }

  @Test
  void rejectedListHasTheEvaluatorsRejectionsInTimeOrder() {
    LocalDateTime now = LocalDateTime.now();
    QuizEntity byAdmin = quiz(8L, QuizStatus.REJECTED);
    byAdmin.setReviewedBy(UserEntity.builder().id(ADMIN_ID).build());
    byAdmin.setReviewedAt(now.minusDays(1));
    QuizEntity byEvaluator = quiz(9L, QuizStatus.REJECTED);
    byEvaluator.setCreatedAt(now);
    when(quizRepository.findByStatus(QuizStatus.REJECTED))
        .thenReturn(List.of(byAdmin, byEvaluator));

    List<AdminQuizData> rejected = service.rejected(null, null);

    assertEquals(9L, rejected.get(0).getId());
    assertNull(rejected.get(0).getReviewedBy());
    assertEquals(ADMIN_ID, rejected.get(1).getReviewedBy());
  }

  @Test
  void queuedCountsIncludeLocalitiesWithNoneQueued() {
    when(quizRepository.countByLocalityForStatus(QuizStatus.QUEUED))
        .thenReturn(List.<Object[]>of(new Object[] {5L, 3L}));
    when(userRepository.findDistinctUserLocalities()).thenReturn(List.of(portBlair, kargil));

    List<QueuedQuizCountData> counts = service.queuedCounts();

    assertEquals(2, counts.size());
    assertEquals("kargil", counts.get(0).getHashtag());
    assertEquals(0, counts.get(0).getQueued());
    assertEquals("portblair", counts.get(1).getHashtag());
    assertEquals(3, counts.get(1).getQueued());
  }

  @Test
  void generateForANotActiveHashtagUsesThatLocality() {
    when(userRepository.findDistinctUserLocalities()).thenReturn(List.of(portBlair));
    when(localityRepository.findByHashtagFlexible("kargil")).thenReturn(Optional.of(kargil));
    when(quizGenerationService.generatePendingQuiz(kargil))
        .thenReturn(Optional.of(quiz(12L, QuizStatus.PENDING)));

    var generated = service.generate("kargil");

    assertEquals(1, generated.size());
    verify(quizGenerationService, never()).generatePendingQuiz(portBlair);
  }

  @Test
  void generateForAnUnknownHashtagIsNotFound() {
    when(userRepository.findDistinctUserLocalities()).thenReturn(List.of(portBlair));
    when(localityRepository.findByHashtagFlexible("nowhere")).thenReturn(Optional.empty());

    assertThrows(DownstreamServiceException.class, () -> service.generate("nowhere"));
  }

  @Test
  void generateSkipsALocalityOnATemporaryAiFailure() {
    when(userRepository.findDistinctUserLocalities()).thenReturn(List.of(kargil, portBlair));
    when(quizGenerationService.generatePendingQuiz(kargil))
        .thenThrow(new AiProviderException("rate limited", AiFailure.RATE_LIMITED));
    when(quizGenerationService.generatePendingQuiz(portBlair))
        .thenReturn(Optional.of(quiz(11L, QuizStatus.PENDING)));

    var generated = service.generate(null);

    assertEquals(1, generated.size());
    assertEquals("portblair", generated.get(0).getHashtag());
  }

  @Test
  void generateThrowsATemporaryAiFailureWhenNothingWasGenerated() {
    when(userRepository.findDistinctUserLocalities()).thenReturn(List.of(kargil, portBlair));
    when(quizGenerationService.generatePendingQuiz(any()))
        .thenThrow(new AiProviderException("outage", AiFailure.TRANSIENT));

    assertThrows(AiProviderException.class, () -> service.generate(null));
    verify(quizGenerationService).generatePendingQuiz(portBlair);
  }

  @Test
  void generateStopsAtOnceOnAConfigAiFailure() {
    when(userRepository.findDistinctUserLocalities()).thenReturn(List.of(kargil, portBlair));
    when(quizGenerationService.generatePendingQuiz(kargil))
        .thenThrow(new AiProviderException("bad key", AiFailure.AUTH_FAILED));

    assertThrows(AiProviderException.class, () -> service.generate(null));
    verify(quizGenerationService, never()).generatePendingQuiz(portBlair);
  }

  private QuizEntity quiz(Long id, QuizStatus status) {
    return QuizEntity.builder()
        .id(id)
        .locality(portBlair)
        .question("Q?")
        .option1(Map.of("text", "a"))
        .option2(Map.of("text", "b"))
        .option3(Map.of("text", "c"))
        .option4(Map.of("text", "d"))
        .answerOptionIndex(1)
        .explanation("E.")
        .status(status)
        .build();
  }
}
