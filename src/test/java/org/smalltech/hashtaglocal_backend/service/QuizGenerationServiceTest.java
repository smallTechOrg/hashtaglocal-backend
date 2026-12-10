package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalMatchers.and;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectSubReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient.AiCompletion;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;

@ExtendWith(MockitoExtension.class)
class QuizGenerationServiceTest {

  private static final String GOOD_REPLY =
      """
      Sure! {"question": "Which river flows through Port Blair?",
      "options": ["Ganga", "Brahmaputra", "Yamuna", "None of these"],
      "answer_index": 4,
      "explanation": "Port Blair has no major river; the city sits on the Andaman islands."}
      """;

  // Repeats the recent question used by the tests below ("Which airport serves Port Blair?").
  private static final String REPEAT_REPLY =
      "{\"question\": \"Which  airport serves PORT BLAIR?\","
          + " \"options\": [\"A\", \"B\", \"C\", \"D\"], \"answer_index\": 1,"
          + " \"explanation\": \"Because.\"}";

  private static final String RECENT_QUESTION = "Which airport serves Port Blair?";

  private static final String GOOD_VERDICT =
      "{\"is_evaluation_passed\": true, \"rejection_reason\": null}";

  private static final String BAD_VERDICT =
      "{\"is_evaluation_passed\": false, \"rejection_reason\": \"INACCURATE\"}";

  // Prompts start with these words, so the mock can tell generation from evaluation.
  private static final String GEN = "Be a quizmaster";
  private static final String EVAL = "Be a quiz evaluator";

  private static final String GENERATED_BY = "router0/claude-sonnet-5-5";

  @Mock private AiClient aiClient;
  @Mock private QuizRepository quizRepository;
  @Mock private QuizPromptService quizPromptService;

  private QuizGenerationService service;

  private final Locality portBlair =
      Locality.builder().id(5L).hashtag("portblair").name("Port Blair").build();

  @BeforeEach
  void setUp() {
    // Real Jackson mapper: the parser is what is under test, not Spring's bean.
    service =
        new QuizGenerationService(aiClient, quizRepository, new ObjectMapper(), quizPromptService);
  }

  @Test
  void validReplyIsSavedAsPendingQuiz() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(GOOD_VERDICT));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    Optional<QuizEntity> saved = service.generatePendingQuiz(portBlair);

    assertTrue(saved.isPresent());
    QuizEntity quiz = saved.get();
    assertEquals(QuizStatus.PENDING, quiz.getStatus());
    assertEquals("Which river flows through Port Blair?", quiz.getQuestion());
    assertEquals(4, quiz.getAnswerOptionIndex());
    assertEquals("None of these", quiz.getOption4().get("text"));
    assertEquals(portBlair, quiz.getLocality());
    assertEquals(GENERATED_BY, quiz.getGeneratedByModel());
  }

  @Test
  void repeatedQuestionIsRejectedAndAiIsAskedAgain() {
    when(aiClient.complete(startsWith(GEN), anyInt()))
        .thenReturn(reply(REPEAT_REPLY), reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(GOOD_VERDICT));
    when(quizRepository.findByLocality_IdAndCreatedAtAfter(anyLong(), any()))
        .thenReturn(List.of(recentQuiz(RECENT_QUESTION)));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    Optional<QuizEntity> saved = service.generatePendingQuiz(portBlair);

    // Repeat on attempt 1 is dropped; attempt 2 is the fresh question and is saved.
    assertTrue(saved.isPresent());
    assertEquals(4, saved.get().getAnswerOptionIndex());
    verify(aiClient, times(2)).complete(startsWith(GEN), anyInt());
    // The repeat never reaches the evaluator.
    verify(aiClient, times(1)).complete(startsWith(EVAL), anyInt());
  }

  @Test
  void badRepliesOnEveryAttemptSaveNothing() {
    when(aiClient.complete(startsWith(GEN), anyInt()))
        .thenReturn(reply("not json at all"), reply(REPEAT_REPLY));
    when(quizRepository.findByLocality_IdAndCreatedAtAfter(anyLong(), any()))
        .thenReturn(List.of(recentQuiz(RECENT_QUESTION)));

    assertFalse(service.generatePendingQuiz(portBlair).isPresent());
    verify(aiClient, times(QuizGenerationService.MIN_ATTEMPTS)).complete(startsWith(GEN), anyInt());
    // Nothing reaches the pending list; the two repeats are kept as DUPLICATE rejections.
    List<QuizEntity> saved = savedQuizzes(2);
    assertTrue(saved.stream().allMatch(q -> q.getStatus() == QuizStatus.REJECTED));
    assertTrue(saved.stream().allMatch(q -> q.getRejectionReason() == QuizRejectReason.DUPLICATE));
  }

  @Test
  void quizRejectedByEvaluationIsRegenerated() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenReturn(reply(BAD_VERDICT), reply(GOOD_VERDICT));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    assertTrue(service.generatePendingQuiz(portBlair).isPresent());
    verify(aiClient, times(2)).complete(startsWith(GEN), anyInt());
    verify(aiClient, times(2)).complete(startsWith(EVAL), anyInt());
    // The retry's generation prompt lists the rejected question so it isn't written again.
    verify(aiClient)
        .complete(
            and(startsWith(GEN), contains("- Which river flows through Port Blair?")), anyInt());
  }

  @Test
  void existingQuestionsGoToTheGeneratorAndTheEvaluator() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(GOOD_VERDICT));
    when(quizRepository.findByLocality_IdAndCreatedAtAfter(anyLong(), any()))
        .thenReturn(List.of(recentQuiz(RECENT_QUESTION)));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    service.generatePendingQuiz(portBlair);

    verify(aiClient).complete(and(startsWith(GEN), contains(RECENT_QUESTION)), anyInt());
    verify(aiClient).complete(and(startsWith(EVAL), contains(RECENT_QUESTION)), anyInt());
  }

  @Test
  void quizBadOnEveryEvaluationIsNeverPendingButEachOneIsKept() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(BAD_VERDICT));

    assertFalse(service.generatePendingQuiz(portBlair).isPresent());
    verify(aiClient, times(QuizGenerationService.MIN_ATTEMPTS))
        .complete(startsWith(EVAL), anyInt());
    // Each rejection is saved with its reason and no reviewer, so the prompt's results count it.
    List<QuizEntity> saved = savedQuizzes(QuizGenerationService.MIN_ATTEMPTS);
    for (QuizEntity quiz : saved) {
      assertEquals(QuizStatus.REJECTED, quiz.getStatus());
      assertEquals(QuizRejectReason.INACCURATE, quiz.getRejectionReason());
      assertEquals(null, quiz.getReviewedBy());
    }
  }

  @Test
  void aReasonTheEvaluatorMadeUpIsSavedAsLowQualityWithANote() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenReturn(reply("{\"is_evaluation_passed\": false, \"rejection_reason\": \"BORING\"}"));

    service.generatePendingQuiz(portBlair);

    QuizEntity first = savedQuizzes(QuizGenerationService.MIN_ATTEMPTS).get(0);
    assertEquals(QuizRejectReason.LOW_QUALITY, first.getRejectionReason());
    assertEquals("Evaluator: BORING", first.getRejectionNote());
  }

  @Test
  void aParaphraseTheEvaluatorSpotsIsSavedAsDuplicate() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenReturn(
            reply("{\"is_evaluation_passed\": false, \"rejection_reason\": \"DUPLICATE\"}"));

    service.generatePendingQuiz(portBlair);

    QuizEntity first = savedQuizzes(QuizGenerationService.MIN_ATTEMPTS).get(0);
    assertEquals(QuizRejectReason.DUPLICATE, first.getRejectionReason());
    assertNull(first.getRejectionNote());
  }

  @Test
  void theEvaluatorsSubReasonIsSavedWhenItBelongsToTheReason() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenReturn(
            reply(
                "{\"is_evaluation_passed\": false, \"rejection_reason\": \"INACCURATE\","
                    + " \"rejection_sub_reason\": \"INACCURATE_ANSWER\"}"),
            // Belongs to LOW_QUALITY, not INACCURATE: dropped.
            reply(
                "{\"is_evaluation_passed\": false, \"rejection_reason\": \"INACCURATE\","
                    + " \"rejection_sub_reason\": \"LOW_QUALITY_VERY_HARD\"}"),
            reply(
                "{\"is_evaluation_passed\": false, \"rejection_reason\": \"LOW_QUALITY\","
                    + " \"rejection_sub_reason\": \"MADE_UP\"}"));

    service.generatePendingQuiz(portBlair);

    List<QuizEntity> saved = savedQuizzes(QuizGenerationService.MIN_ATTEMPTS);
    assertEquals(QuizRejectSubReason.INACCURATE_ANSWER, saved.get(0).getRejectionSubReason());
    assertEquals(QuizRejectReason.INACCURATE, saved.get(1).getRejectionReason());
    assertNull(saved.get(1).getRejectionSubReason());
    assertNull(saved.get(2).getRejectionSubReason());
  }

  @Test
  void anExactRepeatIsSavedAsADuplicateQuiz() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(REPEAT_REPLY));
    when(quizRepository.findByLocality_IdAndCreatedAtAfter(anyLong(), any()))
        .thenReturn(List.of(recentQuiz(RECENT_QUESTION)));

    service.generatePendingQuiz(portBlair);

    QuizEntity first = savedQuizzes(QuizGenerationService.MIN_ATTEMPTS).get(0);
    assertEquals(QuizRejectSubReason.DUPLICATE_QUIZ, first.getRejectionSubReason());
  }

  @Test
  void relevanceAndGuessabilityAreSavedAsLowQuality() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenReturn(
            reply("{\"is_evaluation_passed\": false, \"rejection_reason\": \"GUESSABLE\"}"),
            reply("{\"is_evaluation_passed\": false, \"rejection_reason\": \"NOT_RELEVANT\"}"),
            reply(BAD_VERDICT));

    service.generatePendingQuiz(portBlair);

    List<QuizEntity> saved = savedQuizzes(QuizGenerationService.MIN_ATTEMPTS);
    assertEquals(QuizRejectReason.LOW_QUALITY, saved.get(0).getRejectionReason());
    assertEquals(QuizRejectReason.LOW_QUALITY, saved.get(1).getRejectionReason());
    assertEquals(null, saved.get(0).getRejectionNote());
  }

  @Test
  void quizzesAreStampedWithThePromptThatWroteThem() {
    QuizPromptEntity prompt = generatorPrompt(7L, "Write for {locality}.\n{existingQuizzes}");
    when(quizPromptService.pickGenerator(anyLong(), anySet())).thenReturn(Optional.of(prompt));
    when(aiClient.complete(startsWith("Write for"), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(GOOD_VERDICT));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    QuizEntity saved = service.generatePendingQuiz(portBlair).orElseThrow();

    assertEquals("k7", saved.getQuizPromptKey());
    assertEquals(QuizStatus.PENDING, saved.getStatus());
  }

  @Test
  void aRetryAsksForThePromptAgainSoItCanMoveOn() {
    when(quizPromptService.pickGenerator(anyLong(), anySet()))
        .thenReturn(
            Optional.of(generatorPrompt(1L, "First {locality}")),
            Optional.of(generatorPrompt(2L, "Second {locality}")));
    when(aiClient.complete(startsWith("First"), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith("Second"), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenReturn(reply(BAD_VERDICT), reply(GOOD_VERDICT));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    QuizEntity saved = service.generatePendingQuiz(portBlair).orElseThrow();

    assertEquals("k2", saved.getQuizPromptKey());
    assertEquals("k1", savedQuizzes(2).get(0).getQuizPromptKey());
  }

  @Test
  void everyPromptInTheRotationGetsATryBeforeGivingUp() {
    when(quizPromptService.generatorCount()).thenReturn(5);
    // Hands out the next prompt and records what had been tried when it was asked.
    List<Set<String>> triedAtEachPick = new ArrayList<>();
    when(quizPromptService.pickGenerator(anyLong(), anySet()))
        .thenAnswer(
            call -> {
              Set<String> tried = call.getArgument(1);
              triedAtEachPick.add(Set.copyOf(tried));
              long id = triedAtEachPick.size();
              return Optional.of(generatorPrompt(id, GEN + " " + id + " for {locality}"));
            });
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(BAD_VERDICT));

    assertFalse(service.generatePendingQuiz(portBlair).isPresent());

    verify(aiClient, times(5)).complete(startsWith(GEN), anyInt());
    assertEquals(
        List.of(
            Set.of(),
            Set.of("k1"),
            Set.of("k1", "k2"),
            Set.of("k1", "k2", "k3"),
            Set.of("k1", "k2", "k3", "k4")),
        triedAtEachPick);
    assertEquals(
        List.of("k1", "k2", "k3", "k4", "k5"),
        savedQuizzes(5).stream().map(QuizEntity::getQuizPromptKey).toList());
  }

  @Test
  void fewerPromptsThanTheMinimumStillGetMinAttempts() {
    when(quizPromptService.generatorCount()).thenReturn(1);
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(reply(BAD_VERDICT));

    assertFalse(service.generatePendingQuiz(portBlair).isPresent());

    verify(aiClient, times(QuizGenerationService.MIN_ATTEMPTS)).complete(startsWith(GEN), anyInt());
  }

  @Test
  void theEvaluatorPromptComesFromTheTableWhenThereIsOne() {
    QuizPromptEntity evaluator = generatorPrompt(9L, "Judge {locality}: {quiz}");
    evaluator.setType(QuizPromptType.EVALUATOR);
    when(quizPromptService.activeEvaluator()).thenReturn(Optional.of(evaluator));

    QuizGenerationService.GeneratedQuiz quiz = service.parse(GOOD_REPLY).orElseThrow();

    assertTrue(
        service
            .buildEvaluationPrompt(portBlair, quiz, List.of())
            .startsWith("Judge Port Blair: Question:"));
  }

  @Test
  void aStoredEvaluatorIsAskedForASubReasonFromTheAdminList() {
    QuizPromptEntity evaluator = generatorPrompt(9L, "Judge {locality}: {quiz}\nReply in JSON.");
    evaluator.setType(QuizPromptType.EVALUATOR);
    when(quizPromptService.activeEvaluator()).thenReturn(Optional.of(evaluator));
    QuizGenerationService.GeneratedQuiz quiz = service.parse(GOOD_REPLY).orElseThrow();

    String prompt = service.buildEvaluationPrompt(portBlair, quiz, List.of());

    assertTrue(prompt.contains("Reply in JSON.\nAlso add \"rejection_sub_reason\""));
    for (QuizRejectSubReason subReason : QuizRejectSubReason.values()) {
      assertTrue(prompt.contains(subReason.name()), subReason.name());
    }
  }

  @Test
  void anEvaluatorThatAlreadyAsksForASubReasonIsLeftAsItIs() {
    QuizPromptEntity evaluator =
        generatorPrompt(9L, "Judge {quiz}. Give rejection_sub_reason INACCURATE_ANSWER.");
    evaluator.setType(QuizPromptType.EVALUATOR);
    when(quizPromptService.activeEvaluator()).thenReturn(Optional.of(evaluator));
    QuizGenerationService.GeneratedQuiz quiz = service.parse(GOOD_REPLY).orElseThrow();

    String prompt = service.buildEvaluationPrompt(portBlair, quiz, List.of());

    assertFalse(prompt.contains("Also add"));
  }

  @Test
  void promptsCanAskForRejectedQuizzesTopicsAndARequestId() {
    QuizEntity rejected = recentQuiz("Which lake is next to the park?");
    rejected.setRejectionReason(QuizRejectReason.INACCURATE);
    when(quizRepository.findByLocality_IdAndStatusAndCreatedAtAfter(
            anyLong(), any(QuizStatus.class), any(LocalDateTime.class)))
        .thenReturn(List.of(rejected));

    String prompt =
        service.buildPrompt(
            "{locality}\n{rejectedQuizzes}\nTopics: {topicBank}\nID {requestId}",
            portBlair,
            List.of(),
            null);

    assertTrue(prompt.contains("- Which lake is next to the park? (INACCURATE)"));
    assertTrue(prompt.matches("(?s).*Topics: [\\w ]+\nID .*"));
    assertFalse(prompt.contains("{requestId}"));
    assertFalse(prompt.contains("{topicBank}"));
  }

  @Test
  void aPromptGetsOneRandomTopicFromItsOwnList() {
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < 50; i++) {
      seen.add(
          service.buildPrompt("{locality}: {topicBank}", portBlair, List.of(), "Rivers, Forts"));
    }

    // Only ever one topic, and both get picked.
    assertEquals(Set.of("Port Blair: Rivers", "Port Blair: Forts"), seen);
  }

  @Test
  void aPromptWithNoTopicsOfItsOwnGetsOneDefaultTopic() {
    String prompt = service.buildPrompt("{topicBank}", portBlair, List.of(), "");

    assertTrue(
        Arrays.stream(QuizPromptService.TOPICS.split(","))
            .map(String::trim)
            .anyMatch(prompt::equals));
  }

  @Test
  void blankEntriesInTheTopicListAreSkipped() {
    for (int i = 0; i < 20; i++) {
      assertEquals("Forts", QuizGenerationService.randomTopic(" , Forts ,,"));
    }
  }

  @Test
  void rejectedQuizzesAreNotLookedUpUnlessThePromptAsksForThem() {
    service.buildPrompt(portBlair, List.of());

    verify(quizRepository, never())
        .findByLocality_IdAndStatusAndCreatedAtAfter(any(), any(), any());
  }

  @Test
  void evaluatorUnavailableCountsAsBad() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt())).thenReturn(Optional.empty());

    assertFalse(service.generatePendingQuiz(portBlair).isPresent());
    verify(quizRepository, never()).save(any(QuizEntity.class));
  }

  @Test
  void temporaryEvaluatorFailureCountsAsBadAndTheNextAttemptRuns() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenThrow(new AiProviderException("rate limited", AiFailure.RATE_LIMITED))
        .thenReturn(reply(GOOD_VERDICT));
    when(quizRepository.save(any(QuizEntity.class))).thenAnswer(inv -> inv.getArgument(0));

    assertTrue(service.generatePendingQuiz(portBlair).isPresent());
    verify(aiClient, times(2)).complete(startsWith(GEN), anyInt());
  }

  @Test
  void configEvaluatorFailureIsThrown() {
    when(aiClient.complete(startsWith(GEN), anyInt())).thenReturn(reply(GOOD_REPLY));
    when(aiClient.complete(startsWith(EVAL), anyInt()))
        .thenThrow(new AiProviderException("bad key", AiFailure.AUTH_FAILED));

    assertThrows(AiProviderException.class, () -> service.generatePendingQuiz(portBlair));
    verify(aiClient, times(1)).complete(startsWith(GEN), anyInt());
    verify(quizRepository, never()).save(any(QuizEntity.class));
  }

  @Test
  void parseEvaluationReadsVerdictAndTreatsGarbageAsFail() {
    assertTrue(service.parseEvaluation("Here: " + GOOD_VERDICT).passed());
    assertFalse(service.parseEvaluation(BAD_VERDICT).passed());
    assertEquals("INACCURATE", service.parseEvaluation(BAD_VERDICT).rejectionReason());
    assertFalse(service.parseEvaluation("looks fine to me").passed());
    // Only a JSON boolean true passes; the string "true" does not.
    assertFalse(service.parseEvaluation("{\"is_evaluation_passed\": \"true\"}").passed());
    assertEquals(
        "UNKNOWN", service.parseEvaluation("{\"is_evaluation_passed\": false}").rejectionReason());
  }

  @Test
  void aiUnavailableSavesNothing() {
    when(aiClient.complete(anyString(), anyInt())).thenReturn(Optional.empty());

    assertFalse(service.generatePendingQuiz(portBlair).isPresent());
    verify(quizRepository, never()).save(any(QuizEntity.class));
  }

  @Test
  void parseRejectsWrongOptionCount() {
    String threeOptions =
        "{\"question\": \"Q?\", \"options\": [\"a\", \"b\", \"c\"], \"answer_index\": 1,"
            + " \"explanation\": \"E.\"}";

    assertFalse(service.parse(threeOptions).isPresent());
  }

  @Test
  void parseRejectsDuplicateOptionsAndBadAnswerIndex() {
    String duplicate =
        "{\"question\": \"Q?\", \"options\": [\"Same\", \"same \", \"c\", \"d\"],"
            + " \"answer_index\": 1, \"explanation\": \"E.\"}";
    String badIndex =
        "{\"question\": \"Q?\", \"options\": [\"a\", \"b\", \"c\", \"d\"],"
            + " \"answer_index\": 5, \"explanation\": \"E.\"}";

    assertFalse(service.parse(duplicate).isPresent());
    assertFalse(service.parse(badIndex).isPresent());
  }

  @Test
  void generationPromptListsExistingQuizzesToAvoid() {
    String prompt = service.buildPrompt(portBlair, List.of(RECENT_QUESTION));

    assertTrue(prompt.contains("community of Port Blair in India."));
    assertTrue(prompt.contains("Do NOT repeat or closely paraphrase any of them:"));
    assertTrue(prompt.contains("- " + RECENT_QUESTION));
    assertFalse(prompt.contains("#portblair"));
    assertFalse(prompt.contains("{locality}"));
    assertFalse(prompt.contains("{existingQuizzes}"));
    // The JSON shape keeps its braces.
    assertTrue(prompt.contains("{\"question\": \"...\""));
  }

  @Test
  void generationPromptWithNothingToAvoidHasNoListOrGap() {
    String prompt = service.buildPrompt(portBlair, List.of());

    assertFalse(prompt.contains("already existing quizzes"));
    assertFalse(prompt.contains("{existingQuizzes}"));
    assertFalse(prompt.contains("\n\n\n"));
  }

  @Test
  void evaluationPromptChecksQualityAccuracyAndDuplicates() {
    QuizGenerationService.GeneratedQuiz quiz = service.parse(GOOD_REPLY).orElseThrow();

    String prompt =
        service.buildEvaluationPrompt(portBlair, quiz, List.of("Who built the Cellular Jail?"));
    assertTrue(prompt.contains("related to the locality Port Blair"));
    assertTrue(prompt.contains("Accuracy."));
    assertTrue(prompt.contains("Not guessable."));
    assertTrue(prompt.contains("LOW_QUALITY"));
    assertTrue(prompt.contains("Question: Which river flows through Port Blair?"));
    assertTrue(prompt.contains("4. None of these"));
    assertTrue(prompt.contains("Not a duplicate."));
    assertTrue(prompt.contains("DUPLICATE"));
    assertTrue(prompt.contains("rejection_sub_reason"));
    assertTrue(prompt.contains("LOW_QUALITY_INCONSISTENT_OPTIONS"));
    assertTrue(
        prompt.contains("These are the existing questions:\n- Who built the Cellular Jail?"));
    assertFalse(prompt.contains("{quiz}"));
    assertFalse(prompt.contains("{existingQuizzes}"));
  }

  @Test
  void evaluationPromptWithNoExistingQuestionsHasNoListOrGap() {
    QuizGenerationService.GeneratedQuiz quiz = service.parse(GOOD_REPLY).orElseThrow();

    String prompt = service.buildEvaluationPrompt(portBlair, quiz, List.of());
    assertFalse(prompt.contains("existing questions:"));
    assertFalse(prompt.contains("{existingQuizzes}"));
    assertFalse(prompt.contains("\n\n\n"));
  }

  @Test
  void fillReplacesNamesOnceAndLeavesOtherBracesAlone() {
    String filled =
        QuizGenerationService.fill("{a} and {b} and {unknown}", Map.of("a", "{b} $1", "b", "two"));

    // A value that looks like a placeholder is not filled again, and $ is kept literally.
    assertEquals("{b} $1 and two and {unknown}", filled);
  }

  /** The quizzes passed to save(), in order; checks it was called exactly {@code times} times. */
  private List<QuizEntity> savedQuizzes(int times) {
    ArgumentCaptor<QuizEntity> captor = ArgumentCaptor.forClass(QuizEntity.class);
    verify(quizRepository, times(times)).save(captor.capture());
    return captor.getAllValues();
  }

  private static QuizPromptEntity generatorPrompt(Long id, String text) {
    return QuizPromptEntity.builder()
        .id(id)
        .key("k" + id)
        .version(1)
        .name("Prompt " + id)
        .type(QuizPromptType.GENERATOR)
        .promptText(text)
        .build();
  }

  private static Optional<AiCompletion> reply(String text) {
    return Optional.of(new AiCompletion(text, GENERATED_BY));
  }

  private static QuizEntity recentQuiz(String question) {
    return QuizEntity.builder().question(question).build();
  }
}
