package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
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

@ExtendWith(MockitoExtension.class)
class QuizPromptServiceTest {

  private static final long ADMIN_ID = 3L;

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
  void everyPromptHasOneTurnBeforeAnyHasASecond() {
    List<QuizPromptEntity> rotation = List.of(generator(1L), generator(2L), generator(3L));
    when(promptRepository.lockActiveGenerators()).thenReturn(rotation);
    doAnswer(
            call -> {
              List<Long> ids = call.getArgument(0);
              boolean used = call.getArgument(1);
              rotation.stream()
                  .filter(p -> ids.contains(p.getId()))
                  .forEach(p -> p.setUsedInCycle(used));
              return null;
            })
        .when(promptRepository)
        .setUsedInCycle(anyList(), anyBoolean());

    for (int cycle = 0; cycle < 20; cycle++) {
      Set<Long> picked = new HashSet<>();
      for (int turn = 0; turn < rotation.size(); turn++) {
        picked.add(service.pickGenerator().orElseThrow().getId());
      }
      assertEquals(Set.of(1L, 2L, 3L), picked);
    }
  }

  @Test
  void nothingIsPickedWhenTheRotationIsEmpty() {
    when(promptRepository.lockActiveGenerators()).thenReturn(List.of());

    assertTrue(service.pickGenerator().isEmpty());
    verify(promptRepository, never()).setUsedInCycle(anyList(), anyBoolean());
  }

  private static QuizPromptEntity generator(Long id) {
    return QuizPromptEntity.builder().id(id).type(QuizPromptType.GENERATOR).build();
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
  void promptsWithEnoughDecisionsAreRankedAheadOfTheRest() {
    QuizPromptEntity topicBank = prompt(1L, "topic-bank", 1, true);
    QuizPromptEntity small = prompt(2L, "v1-1", 1, true);
    QuizPromptEntity plain = prompt(3L, "v1", 1, true);
    when(promptRepository.findLatestOfType("GENERATOR"))
        .thenReturn(List.of(plain, small, topicBank));
    when(promptRepository.findLatestOfType("EVALUATOR")).thenReturn(List.of());
    when(quizRepository.promptResults())
        .thenReturn(
            List.of(
                row(1L, 119, 28, 70, 14, 7), // 64% overall, 84 decisions
                row(
                    2L, 14, 1, 6, 1,
                    6), // higher rate, but only 7 decisions: listed after the ranked ones
                row(3L, 120, 40, 40, 30, 10)));

    QuizPromptsOverviewData overview = service.overview();

    assertEquals("topic-bank", overview.getBestPromptKey());
    assertEquals(
        List.of("topic-bank", "v1", "v1-1"),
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
  void anUnreadableReplyIsCountedAndCanTakeThePromptOutOfTheRotation() {
    QuizPromptEntity broken = prompt(4L, "broken", 1, true);
    when(promptRepository.removeIfUnreadable(4L, QuizPromptService.MAX_UNREADABLE_IN_A_ROW))
        .thenReturn(1);

    service.recordReply(broken, false);

    verify(promptRepository).countUnreadableReply(4L);
    verify(promptRepository).removeIfUnreadable(4L, QuizPromptService.MAX_UNREADABLE_IN_A_ROW);
    verify(promptRepository, never()).resetUnreadableInARow(anyLong());
  }

  @Test
  void aReadableReplyEndsTheRunOfUnreadableOnes() {
    service.recordReply(prompt(4L, "ok", 1, true), true);

    verify(promptRepository).resetUnreadableInARow(4L);
    verify(promptRepository, never()).countUnreadableReply(anyLong());
  }

  @Test
  void unreadableRepliesLowerTheLlmApproveRate() {
    // 8 quizzes, 2 rejected by the LLM, plus 2 replies that were not a quiz: 6 of 10 drafts.
    QuizPromptStatsData stats = QuizPromptService.stats(8, 2, 0, 0, 6, 2);

    assertEquals(2, stats.getUnreadable());
    assertEquals(8, stats.getGenerated());
    assertEquals(0.6, stats.getLlmApproveRate(), 1e-9);
  }

  @Test
  void addingAnAutoRemovedPromptBackGivesItAFreshRun() {
    QuizPromptEntity removed = prompt(5L, "v1", 1, false);
    removed.setAutoRemoved(true);
    removed.setUnreadableInARow(3);
    removed.setUnreadableReplies(3);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("v1")).thenReturn(Optional.of(removed));
    when(promptRepository.save(any(QuizPromptEntity.class))).thenAnswer(i -> i.getArgument(0));
    when(quizRepository.promptResults()).thenReturn(List.of());

    QuizPromptData data = service.setRotation("v1", true);

    assertTrue(data.isActive());
    assertFalse(data.isAutoRemoved());
    assertEquals(0, removed.getUnreadableInARow());
    assertEquals(3, data.getStats().getUnreadable()); // the total is history, it stays
  }

  @Test
  void deletingAPromptMarksEveryVersion() {
    when(promptRepository.findFirstByKeyOrderByVersionDesc("test"))
        .thenReturn(Optional.of(prompt(7L, "test", 2, true)));

    service.delete("test");

    verify(promptRepository).markDeleted("test");
  }

  @Test
  void theEvaluatorCannotBeDeleted() {
    QuizPromptEntity evaluator = prompt(9L, "evaluation", 1, true);
    evaluator.setType(QuizPromptType.EVALUATOR);
    when(promptRepository.findFirstByKeyOrderByVersionDesc("evaluation"))
        .thenReturn(Optional.of(evaluator));

    assertThrows(DownstreamServiceException.class, () -> service.delete("evaluation"));
    verify(promptRepository, never()).markDeleted(anyString());
  }

  @Test
  void aDeletedPromptCannotBeEditedOrDeletedAgain() {
    QuizPromptEntity deleted = prompt(7L, "test", 1, false);
    deleted.setDeletedAt(LocalDateTime.now());
    when(promptRepository.findFirstByKeyOrderByVersionDesc("test"))
        .thenReturn(Optional.of(deleted));

    assertThrows(DownstreamServiceException.class, () -> service.delete("test"));
    assertThrows(DownstreamServiceException.class, () -> service.setRotation("test", true));
    assertThrows(
        DownstreamServiceException.class,
        () -> service.update("test", "New name", null, null, ADMIN_ID));
    verify(promptRepository, never()).markDeleted(anyString());
    verify(promptRepository, never()).save(any(QuizPromptEntity.class));
  }

  @Test
  void rejectionReasonsAreSplitByWhoRejected() {
    when(promptRepository.existsById(5L)).thenReturn(true);
    when(quizRepository.rejectionReasonsForPrompt(5L))
        .thenReturn(
            List.of(
                new Object[] {"LLM", "LOW_QUALITY", 11L},
                new Object[] {"ADMIN", "INACCURATE", 4L},
                new Object[] {"LLM", null, 1L}));

    List<QuizRejectionReasonData> reasons = service.rejectionReasons(5L);

    assertEquals("LLM", reasons.get(0).getRejectedBy());
    assertEquals(11, reasons.get(0).getCount());
    assertEquals("ADMIN", reasons.get(1).getRejectedBy());
    assertEquals("UNKNOWN", reasons.get(2).getReason());
  }

  @Test
  void unknownPromptsAreNotFound() {
    when(promptRepository.findByKeyOrderByVersionDesc(anyString())).thenReturn(List.of());
    when(promptRepository.existsById(anyLong())).thenReturn(false);

    assertThrows(DownstreamServiceException.class, () -> service.versions("nope"));
    assertThrows(DownstreamServiceException.class, () -> service.rejectionReasons(99L));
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
   * A row of QuizRepository.promptResults(): id, generated, llm rejected, approved, rejected,
   * pending.
   */
  private static Object[] row(
      long id, long generated, long llmRejected, long approved, long rejected, long pending) {
    return new Object[] {id, generated, llmRejected, approved, rejected, pending};
  }
}
