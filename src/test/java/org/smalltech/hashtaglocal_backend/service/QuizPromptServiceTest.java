package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptData;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptStatsData;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptsOverviewData;
import org.smalltech.hashtaglocal_backend.model.response.QuizRejectionReasonData;
import org.smalltech.hashtaglocal_backend.repository.QuizPromptRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class QuizPromptServiceTest {

  private static final long ADMIN_ID = 3L;
  private static final long LOCALITY = 5L;

  @Mock private QuizPromptRepository promptRepository;
  @Mock private QuizRepository quizRepository;
  @Mock private UserRepository userRepository;

  @InjectMocks private QuizPromptService service;

  @BeforeEach
  void adminIsKnown() {
    lenient()
        .when(userRepository.getReferenceById(ADMIN_ID))
        .thenReturn(UserEntity.builder().id(ADMIN_ID).build());
  }

  @Test
  void aPromptUsedInTheLocalitysLastQuizzesIsNotPicked() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L), generator(3L), generator(4L)));
    // N = 4 prompts, so the last 3 quizzes are looked at: D, B, A are out, only C is left.
    when(quizRepository.recentPromptKeys(eq(LOCALITY), any(Pageable.class)))
        .thenReturn(List.of("p4", "p2", "p1"));

    for (int i = 0; i < 30; i++) {
      assertEquals(3L, service.pickGenerator(LOCALITY, Set.of()).orElseThrow().getId());
    }
    ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
    verify(quizRepository, org.mockito.Mockito.atLeastOnce())
        .recentPromptKeys(eq(LOCALITY), page.capture());
    assertEquals(3, page.getValue().getPageSize());
  }

  @Test
  void everyPromptComesUpOncePerRoundForALocality() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L), generator(3L), generator(4L)));
    List<String> history = new ArrayList<>(); // newest first, like the query
    when(quizRepository.recentPromptKeys(eq(LOCALITY), any(Pageable.class)))
        .thenAnswer(
            call -> {
              int size = ((Pageable) call.getArgument(1)).getPageSize();
              return List.copyOf(history.subList(0, Math.min(size, history.size())));
            });

    List<String> picked = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      String key = service.pickGenerator(LOCALITY, Set.of()).orElseThrow().getKey();
      history.add(0, key);
      picked.add(key);
    }

    // Any 4 picks in a row are 4 different prompts.
    for (int i = 0; i + 4 <= picked.size(); i++) {
      assertEquals(4, new HashSet<>(picked.subList(i, i + 4)).size(), "picks " + picked);
    }
  }

  @Test
  void handEnteredAndMissingQuizzesDoNotRuleAnyPromptOut() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L), generator(3L)));
    when(quizRepository.recentPromptKeys(eq(LOCALITY), any(Pageable.class)))
        .thenReturn(Arrays.asList(null, "p1"));

    Set<Long> picked = new HashSet<>();
    for (int i = 0; i < 100; i++) {
      picked.add(service.pickGenerator(LOCALITY, Set.of()).orElseThrow().getId());
    }
    assertEquals(Set.of(2L, 3L), picked);
  }

  @Test
  void aSinglePromptIsAlwaysPickedWithoutLookingAtTheHistory() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L)));

    assertEquals(1L, service.pickGenerator(LOCALITY, Set.of()).orElseThrow().getId());
    verify(quizRepository, never()).recentPromptKeys(anyLong(), any(Pageable.class));
  }

  @Test
  void nothingIsPickedWhenTheRotationIsEmpty() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR)).thenReturn(List.of());

    assertTrue(service.pickGenerator(LOCALITY, Set.of()).isEmpty());
  }

  @Test
  void aPromptAlreadyTriedForThisQuizIsNotPickedAgain() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L), generator(3L), generator(4L)));
    // p2 and p3 are recent, p1 and p4 were tried in this run: p2 or p3 is still picked.
    when(quizRepository.recentPromptKeys(eq(LOCALITY), any(Pageable.class)))
        .thenReturn(List.of("p2", "p3"));

    Set<Long> picked = new HashSet<>();
    for (int i = 0; i < 100; i++) {
      picked.add(service.pickGenerator(LOCALITY, Set.of("p1", "p4")).orElseThrow().getId());
    }
    assertEquals(Set.of(2L, 3L), picked);
  }

  @Test
  void theLastUntriedPromptIsPickedWithoutLookingAtTheHistory() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L), generator(3L)));

    assertEquals(2L, service.pickGenerator(LOCALITY, Set.of("p1", "p3")).orElseThrow().getId());
    verify(quizRepository, never()).recentPromptKeys(anyLong(), any(Pageable.class));
  }

  @Test
  void onceEveryPromptWasTriedAnyCanGoAgain() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L)));
    when(quizRepository.recentPromptKeys(eq(LOCALITY), any(Pageable.class)))
        .thenReturn(List.of("p2"));

    assertEquals(1L, service.pickGenerator(LOCALITY, Set.of("p1", "p2")).orElseThrow().getId());
  }

  @Test
  void generatorCountIsTheRotationSize() {
    when(promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR))
        .thenReturn(List.of(generator(1L), generator(2L), generator(3L)));

    assertEquals(3, service.generatorCount());
  }

  private static QuizPromptEntity generator(Long id) {
    return QuizPromptEntity.builder().id(id).key("p" + id).type(QuizPromptType.GENERATOR).build();
  }

  @Test
  void ratesAreWorkedOutFromTheCounts() {
    // The figures on the approved Prompts screen: 119 written, 28 rejected by the evaluator,
    // 70 approved and 14 rejected by admins, 7 still waiting.
    QuizPromptStatsData stats = QuizPromptService.stats(119, 28, 70, 14, 7);

    assertEquals(91, stats.getLlmApproved());
    assertEquals(91.0 / 119, stats.getLlmApproveRate(), 1e-9);
    assertEquals(70.0 / 84, stats.getAdminApproveRate(), 1e-9);
    assertEquals(91.0 / 119 * 70 / 84, stats.getOverallRate(), 1e-9);
  }

  @Test
  void ratesAreEmptyUntilThereIsSomethingToDivideBy() {
    QuizPromptStatsData none = QuizPromptService.stats(0, 0, 0, 0, 0);
    assertNull(none.getLlmApproveRate());
    assertNull(none.getOverallRate());

    // Written but no admin decision yet: no overall rate.
    QuizPromptStatsData undecided = QuizPromptService.stats(14, 3, 0, 0, 11);
    assertEquals(11.0 / 14, undecided.getLlmApproveRate(), 1e-9);
    assertNull(undecided.getAdminApproveRate());
    assertNull(undecided.getOverallRate());
  }

  @Test
  void promptsAreRankedByOverallRateHoweverFewDecisionsTheyHave() {
    QuizPromptEntity topicBank = prompt(1L, "topic-bank", 1, true);
    QuizPromptEntity small = prompt(2L, "v1-1", 1, true);
    QuizPromptEntity plain = prompt(3L, "v1", 1, true);
    when(promptRepository.findLatestOfType("GENERATOR"))
        .thenReturn(List.of(plain, small, topicBank));
    when(promptRepository.findLatestOfType("EVALUATOR")).thenReturn(List.of());
    when(quizRepository.promptResults())
        .thenReturn(
            List.of(
                row("topic-bank", 119, 28, 70, 14, 7), // 64% overall, 84 decisions
                row("v1-1", 14, 1, 6, 1, 6), // 80% overall from only 7 decisions: still the best
                row("v1", 120, 40, 40, 30, 10))); // 38% overall

    QuizPromptsOverviewData overview = service.overview();

    assertEquals("v1-1", overview.getBestPromptKey());
    assertEquals(
        List.of("v1-1", "topic-bank", "v1"),
        overview.getPrompts().stream().map(QuizPromptData::getKey).toList());
    assertNull(overview.getEvaluator());
  }

  @Test
  void aPromptThatWroteNothingYetShowsZeros() {
    when(promptRepository.findLatestOfType("GENERATOR"))
        .thenReturn(List.of(prompt(1L, "new", 1, true)));
    when(promptRepository.findLatestOfType("EVALUATOR")).thenReturn(List.of());
    when(quizRepository.promptResults()).thenReturn(List.of());

    QuizPromptsOverviewData overview = service.overview();

    assertEquals(0, overview.getPrompts().get(0).getStats().getGenerated());
    assertNull(overview.getBestPromptKey());
  }

  @Test
  void newTextAddsTheNextVersionAndKeepsTheRotationSetting() {
    QuizPromptEntity v1 = prompt(1L, "v1", 1, false);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(v1));
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));

    QuizPromptData edited = service.update("v1", null, "New text for {locality}", null, ADMIN_ID);

    assertEquals(2, edited.getVersion());
    assertEquals("v1", edited.getKey());
    assertFalse(edited.isActive()); // it was out of the rotation, and stays out
    assertEquals(0, edited.getStats().getGenerated()); // results start from zero
    assertFalse(v1.isActive());
    verify(promptRepository).saveAndFlush(v1);
    ArgumentCaptor<QuizPromptEntity> saved = ArgumentCaptor.forClass(QuizPromptEntity.class);
    verify(promptRepository).save(saved.capture());
    assertEquals(ADMIN_ID, saved.getValue().getCreatedBy().getId());
    assertEquals("New text for {locality}", saved.getValue().getPromptText());
  }

  @Test
  void aNewVersionOfAnActivePromptIsActive() {
    QuizPromptEntity v1 = prompt(1L, "v1", 1, true);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(v1));
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));

    assertTrue(service.update("v1", null, "Changed {locality}", null, ADMIN_ID).isActive());
  }

  @Test
  void aNewNameAloneIsSavedOnTheCurrentVersion() {
    QuizPromptEntity v1 = prompt(1L, "v1", 1, true);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(v1));
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));
    when(quizRepository.promptResults()).thenReturn(List.of());

    QuizPromptData edited = service.update("v1", "Better name", v1.getPromptText(), null, ADMIN_ID);

    assertEquals(1, edited.getVersion());
    assertEquals("Better name", edited.getName());
    verify(promptRepository, never()).saveAndFlush(any());
  }

  @Test
  void aNewTopicListIsSavedOnTheCurrentVersion() {
    QuizPromptEntity v1 = prompt(1L, "v1", 1, true);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(v1));
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));
    when(quizRepository.promptResults()).thenReturn(List.of());

    QuizPromptData edited = service.update("v1", null, null, "Rivers, Forts", ADMIN_ID);

    assertEquals(1, edited.getVersion());
    assertEquals("Rivers, Forts", edited.getTopics());
    verify(promptRepository, never()).saveAndFlush(any());
  }

  @Test
  void textWithoutThePlaceholderTheModelNeedsIsRefused() {
    QuizPromptEntity v1 = prompt(1L, "v1", 1, true);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(v1));

    assertThrows(
        DownstreamServiceException.class,
        () -> service.update("v1", null, "No locality here", null, ADMIN_ID));
    assertThrows(
        DownstreamServiceException.class, () -> service.create("Name", " ", null, ADMIN_ID));
    verify(promptRepository, never()).save(any());
  }

  @Test
  void theEvaluatorNeedsTheQuizPlaceholderToo() {
    QuizPromptEntity evaluator = prompt(9L, "evaluation", 1, true);
    evaluator.setType(QuizPromptType.EVALUATOR);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("evaluation"))
        .thenReturn(Optional.of(evaluator));

    assertThrows(
        DownstreamServiceException.class,
        () -> service.update("evaluation", null, "Judge {locality}", null, ADMIN_ID));
  }

  @Test
  void createdPromptsGetAUniqueKeyFromTheirName() {
    when(promptRepository.existsByKey("promptv1-uuid")).thenReturn(true);
    when(promptRepository.existsByKey("promptv1-uuid-2")).thenReturn(false);
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));

    QuizPromptData created =
        service.create(
            "Promptv1 + UUID", "Write for {locality}", " History ,, Food,History", ADMIN_ID);

    assertEquals("promptv1-uuid-2", created.getKey());
    assertEquals(1, created.getVersion());
    assertTrue(created.isActive());
    assertEquals("History, Food", created.getTopics()); // trimmed, no blanks or repeats
    assertEquals(QuizPromptType.GENERATOR, created.getType());
  }

  @Test
  void onlyGeneratorsCanLeaveTheRotation() {
    QuizPromptEntity evaluator = prompt(9L, "evaluation", 1, true);
    evaluator.setType(QuizPromptType.EVALUATOR);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("evaluation"))
        .thenReturn(Optional.of(evaluator));

    assertThrows(DownstreamServiceException.class, () -> service.setRotation("evaluation", false));
  }

  @Test
  void removingAPromptFromTheRotationKeepsItsVersion() {
    QuizPromptEntity v2 = prompt(5L, "v1", 2, true);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(v2));
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));
    when(quizRepository.promptResults()).thenReturn(List.of());

    QuizPromptData data = service.setRotation("v1", false);

    assertFalse(data.isActive());
    assertEquals(2, data.getVersion());
  }

  @Test
  void rejectionReasonsAreSplitByWhoRejected() {
    when(promptRepository.existsByKey("v1")).thenReturn(true);
    when(quizRepository.rejectionReasonsForPrompt("v1"))
        .thenReturn(
            List.of(
                new Object[] {"LLM", "LOW_QUALITY", 11L},
                new Object[] {"ADMIN", "INACCURATE", 4L},
                new Object[] {"LLM", null, 1L}));

    List<QuizRejectionReasonData> reasons = service.rejectionReasons("v1");

    assertEquals("LLM", reasons.get(0).getRejectedBy());
    assertEquals(11, reasons.get(0).getCount());
    assertEquals("ADMIN", reasons.get(1).getRejectedBy());
    assertEquals("UNKNOWN", reasons.get(2).getReason());
  }

  @Test
  void unknownPromptsAreNotFound() {
    when(promptRepository.findByKeyOrderByVersionDesc(anyString())).thenReturn(List.of());
    when(promptRepository.existsByKey(anyString())).thenReturn(false);

    assertThrows(DownstreamServiceException.class, () -> service.versions("nope"));
    assertThrows(DownstreamServiceException.class, () -> service.rejectionReasons("nope"));
  }

  private static QuizPromptEntity prompt(Long id, String key, int version, boolean active) {
    return QuizPromptEntity.builder()
        .id(id)
        .key(key)
        .version(version)
        .name("Prompt " + key)
        .type(QuizPromptType.GENERATOR)
        .promptText("Write for {locality}")
        .active(active)
        .build();
  }

  /**
   * A row of QuizRepository.promptResults(): key, generated, llm rejected, approved, rejected,
   * pending.
   */
  private static Object[] row(
      String key, long generated, long llmRejected, long approved, long rejected, long pending) {
    return new Object[] {key, generated, llmRejected, approved, rejected, pending};
  }
}
