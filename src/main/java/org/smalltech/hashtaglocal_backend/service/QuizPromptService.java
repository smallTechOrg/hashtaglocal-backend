package org.smalltech.hashtaglocal_backend.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptData;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptStatsData;
import org.smalltech.hashtaglocal_backend.model.response.QuizPromptsOverviewData;
import org.smalltech.hashtaglocal_backend.model.response.QuizRejectionReasonData;
import org.smalltech.hashtaglocal_backend.repository.QuizPromptRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The quiz prompts: which one writes the next quiz, which one checks it, how each one has done, and
 * the ops-portal edits (create, new version, in or out of the rotation, delete).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuizPromptService {

  /** A prompt is only called the best after this many admin approve or reject decisions. */
  static final int MIN_DECISIONS_FOR_BEST = 20;

  /** The topics a prompt with {topicBank} uses until it has a list of its own. */
  public static final String TOPICS =
      "History, Geography, Food, Festivals, Landmarks, Civic life, Famous people";

  /** Unreadable replies in a row that take a generator prompt out of the rotation. */
  static final int MAX_UNREADABLE_IN_A_ROW = 3;

  private static final int MAX_KEY_LENGTH = 30;

  private final QuizPromptRepository promptRepository;
  private final QuizRepository quizRepository;
  private final UserRepository userRepository;

  // ------------------------------------------------------------ generation

  /**
   * The generator prompt for the next try; empty when none is in the rotation. Picks at random
   * among the prompts not yet used in this cycle, and starts a new cycle once all have been used.
   * Runs in its own transaction so the turn is saved at once, not after the AI calls.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Optional<QuizPromptEntity> pickGenerator() {
    List<QuizPromptEntity> rotation = promptRepository.lockActiveGenerators();
    if (rotation.isEmpty()) {
      return Optional.empty();
    }
    List<QuizPromptEntity> waiting = rotation.stream().filter(p -> !p.isUsedInCycle()).toList();
    if (waiting.isEmpty()) {
      promptRepository.setUsedInCycle(
          rotation.stream().map(QuizPromptEntity::getId).toList(), false);
      waiting = rotation;
    }
    QuizPromptEntity chosen = waiting.get(ThreadLocalRandom.current().nextInt(waiting.size()));
    promptRepository.setUsedInCycle(List.of(chosen.getId()), true);
    return Optional.of(chosen);
  }

  /**
   * Notes whether a generator's reply could be read as a quiz. An unreadable one counts against the
   * prompt; after {@link #MAX_UNREADABLE_IN_A_ROW} in a row it leaves the rotation, so a broken
   * prompt stops taking turns. With none left, generation falls back to the built-in prompt. Runs
   * in its own transaction so the count is kept even if the run fails later.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void recordReply(QuizPromptEntity prompt, boolean readable) {
    if (readable) {
      promptRepository.resetUnreadableInARow(prompt.getId());
      return;
    }
    promptRepository.countUnreadableReply(prompt.getId());
    if (promptRepository.removeIfUnreadable(prompt.getId(), MAX_UNREADABLE_IN_A_ROW) > 0) {
      log.warn(
          "Quiz prompt {} (v{}) left the rotation: {} replies in a row could not be read",
          prompt.getKey(),
          prompt.getVersion(),
          MAX_UNREADABLE_IN_A_ROW);
    }
  }

  /** The evaluation prompt in use; empty when none has been added. */
  @Transactional(readOnly = true)
  public Optional<QuizPromptEntity> activeEvaluator() {
    return promptRepository.findFirstByTypeAndActiveTrueOrderByVersionDesc(
        QuizPromptType.EVALUATOR);
  }

  // ------------------------------------------------------------- dashboard

  /** The Prompts tab: generators with their results (ranked ones first), and the evaluator. */
  @Transactional(readOnly = true)
  public QuizPromptsOverviewData overview() {
    Map<Long, long[]> counts = quizCounts();
    List<QuizPromptData> prompts =
        new ArrayList<>(
            promptRepository.findLatestOfType(QuizPromptType.GENERATOR.name()).stream()
                .map(p -> toData(p, statsOf(p, counts)))
                .toList());
    // Prompts with enough admin decisions to be ranked come first, best first; the rest follow.
    prompts.sort(
        Comparator.comparing(
                (QuizPromptData p) -> decisions(p.getStats()) >= MIN_DECISIONS_FOR_BEST ? 0 : 1)
            .thenComparing(
                (QuizPromptData p) -> p.getStats().getOverallRate(),
                Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(QuizPromptData::getName));

    String best =
        prompts.stream()
            .filter(p -> decisions(p.getStats()) >= MIN_DECISIONS_FOR_BEST)
            .filter(p -> p.getStats().getOverallRate() != null)
            .max(Comparator.comparing(p -> p.getStats().getOverallRate()))
            .map(QuizPromptData::getKey)
            .orElse(null);

    QuizPromptData evaluator =
        promptRepository.findLatestOfType(QuizPromptType.EVALUATOR.name()).stream()
            .findFirst()
            .map(p -> toData(p, null))
            .orElse(null);
    return QuizPromptsOverviewData.builder()
        .prompts(prompts)
        .bestPromptKey(best)
        .minDecisionsForBest(MIN_DECISIONS_FOR_BEST)
        .evaluator(evaluator)
        .build();
  }

  /** Every version of one prompt, newest first. */
  @Transactional(readOnly = true)
  public List<QuizPromptData> versions(String key) {
    List<QuizPromptEntity> versions = promptRepository.findByKeyOrderByVersionDesc(key);
    if (versions.isEmpty()) {
      throw notFound(key);
    }
    Map<Long, long[]> counts = quizCounts();
    return versions.stream().map(p -> toData(p, statsOf(p, counts))).toList();
  }

  /** Why one prompt version's quizzes were rejected, split by the evaluator and by admins. */
  @Transactional(readOnly = true)
  public List<QuizRejectionReasonData> rejectionReasons(Long promptId) {
    if (!promptRepository.existsById(promptId)) {
      throw notFound(String.valueOf(promptId));
    }
    return quizRepository.rejectionReasonsForPrompt(promptId).stream()
        .map(
            row ->
                new QuizRejectionReasonData(
                    (String) row[0], row[1] == null ? "UNKNOWN" : (String) row[1], count(row[2])))
        .toList();
  }

  // ---------------------------------------------------------------- edits

  /** Adds a generator prompt (version 1) to the rotation. */
  @Transactional
  public QuizPromptData create(String name, String text, String topics, Long adminUserId) {
    validate(QuizPromptType.GENERATOR, text);
    QuizPromptEntity saved =
        promptRepository.save(
            QuizPromptEntity.builder()
                .key(newKey(name.trim()))
                .version(1)
                .name(name.trim())
                .type(QuizPromptType.GENERATOR)
                .promptText(text.trim())
                .topics(cleanTopics(topics))
                .active(true)
                .createdBy(userRepository.getReferenceById(adminUserId))
                .build());
    return toData(saved, emptyStats());
  }

  /**
   * Edits a prompt. New text adds the next version, which keeps the rotation setting of the one it
   * replaces and starts with no results. A new name or topic list alone is saved in place.
   */
  @Transactional
  public QuizPromptData update(
      String key, String name, String text, String topics, Long adminUserId) {
    QuizPromptEntity latest = latest(key);
    String newName = name == null || name.isBlank() ? latest.getName() : name.trim();
    String newTopics = topics == null ? latest.getTopics() : cleanTopics(topics);
    boolean textChanged = text != null && !text.trim().equals(latest.getPromptText());

    if (!textChanged) {
      latest.setName(newName);
      latest.setTopics(newTopics);
      QuizPromptEntity saved = promptRepository.save(latest);
      return toData(saved, statsOf(saved));
    }
    validate(latest.getType(), text);
    // Only one version of a prompt is active at a time (a unique index enforces it), so the old
    // one is switched off and written first.
    boolean wasActive = latest.isActive();
    latest.setActive(false);
    promptRepository.saveAndFlush(latest);
    QuizPromptEntity saved =
        promptRepository.save(
            QuizPromptEntity.builder()
                .key(key)
                .version(latest.getVersion() + 1)
                .name(newName)
                .type(latest.getType())
                .promptText(text.trim())
                .topics(newTopics)
                .active(wasActive || latest.getType() == QuizPromptType.EVALUATOR)
                // An edit does not give the prompt a second turn in the current cycle.
                .usedInCycle(latest.isUsedInCycle())
                .createdBy(userRepository.getReferenceById(adminUserId))
                .build());
    return toData(saved, emptyStats());
  }

  /** Adds a generator prompt to the rotation or removes it. */
  @Transactional
  public QuizPromptData setRotation(String key, boolean active) {
    QuizPromptEntity latest = latest(key);
    if (latest.getType() != QuizPromptType.GENERATOR) {
      throw new DownstreamServiceException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Only generator prompts can be added to or removed from the rotation.");
    }
    latest.setActive(active);
    // An admin's choice replaces the automatic one; adding it back gives it a fresh run.
    latest.setAutoRemoved(false);
    if (active) {
      latest.setUnreadableInARow(0);
    }
    QuizPromptEntity saved = promptRepository.save(latest);
    return toData(saved, statsOf(saved));
  }

  /**
   * Deletes a generator prompt: every version leaves the rotation and the dashboard. Its rows stay,
   * because its quizzes point at them; its quizzes, pending ones included, are not touched. The
   * evaluator cannot be deleted, since every quiz is checked by it.
   */
  @Transactional
  public void delete(String key) {
    if (latest(key).getType() != QuizPromptType.GENERATOR) {
      throw badRequest("Only generator prompts can be deleted.");
    }
    promptRepository.markDeleted(key);
  }

  // -------------------------------------------------------------- helpers

  /** The newest version of a prompt that has not been deleted. */
  private QuizPromptEntity latest(String key) {
    return promptRepository
        .findFirstByKeyOrderByVersionDesc(key)
        .filter(p -> p.getDeletedAt() == null)
        .orElseThrow(() -> notFound(key));
  }

  /** A generator needs {locality}; the evaluator also needs {quiz}, or it judges nothing. */
  private static void validate(QuizPromptType type, String text) {
    if (text == null || text.isBlank()) {
      throw badRequest("The prompt text cannot be empty.");
    }
    List<String> required =
        switch (type) {
          case GENERATOR -> List.of("{locality}");
          case EVALUATOR -> List.of("{locality}", "{quiz}");
        };
    for (String placeholder : required) {
      if (!text.contains(placeholder)) {
        throw badRequest("The prompt text must contain " + placeholder + ".");
      }
    }
  }

  /** A short, unique key from the prompt name, e.g. "Promptv1 + UUID" becomes "promptv1-uuid". */
  private String newKey(String name) {
    String base =
        name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    if (base.isEmpty()) {
      base = "prompt";
    }
    base = base.substring(0, Math.min(base.length(), MAX_KEY_LENGTH - 4));
    String key = base;
    for (int n = 2; promptRepository.existsByKey(key); n++) {
      key = base + "-" + n;
    }
    return key;
  }

  /** Quiz counts by prompt id: generated, LLM rejected, admin approved, admin rejected, pending. */
  private Map<Long, long[]> quizCounts() {
    Map<Long, long[]> counts = new HashMap<>();
    for (Object[] row : quizRepository.promptResults()) {
      counts.put(
          ((Number) row[0]).longValue(),
          new long[] {count(row[1]), count(row[2]), count(row[3]), count(row[4]), count(row[5])});
    }
    return counts;
  }

  /** A generator's results with its unreadable replies; null for the evaluator. */
  private static QuizPromptStatsData statsOf(QuizPromptEntity prompt, Map<Long, long[]> counts) {
    if (prompt.getType() != QuizPromptType.GENERATOR) {
      return null;
    }
    long[] c = counts.getOrDefault(prompt.getId(), new long[5]);
    return stats(c[0], c[1], c[2], c[3], c[4], prompt.getUnreadableReplies());
  }

  private QuizPromptStatsData statsOf(QuizPromptEntity prompt) {
    return statsOf(prompt, quizCounts());
  }

  private static QuizPromptStatsData emptyStats() {
    return stats(0, 0, 0, 0, 0);
  }

  static QuizPromptStatsData stats(
      long generated, long llmRejected, long adminApproved, long adminRejected, long pending) {
    return stats(generated, llmRejected, adminApproved, adminRejected, pending, 0);
  }

  /**
   * The rates. An unreadable reply is a draft the LLM did not get right, so it lowers the LLM
   * approve rate like a rejection.
   */
  static QuizPromptStatsData stats(
      long generated,
      long llmRejected,
      long adminApproved,
      long adminRejected,
      long pending,
      long unreadable) {
    long llmApproved = generated - llmRejected;
    long drafts = generated + unreadable;
    Double llmRate = drafts == 0 ? null : (double) llmApproved / drafts;
    long decided = adminApproved + adminRejected;
    Double adminRate = decided == 0 ? null : (double) adminApproved / decided;
    Double overall = llmRate == null || adminRate == null ? null : llmRate * adminRate;
    return QuizPromptStatsData.builder()
        .generated(generated)
        .llmApproved(llmApproved)
        .llmRejected(llmRejected)
        .adminApproved(adminApproved)
        .adminRejected(adminRejected)
        .pending(pending)
        .unreadable(unreadable)
        .llmApproveRate(llmRate)
        .adminApproveRate(adminRate)
        .overallRate(overall)
        .build();
  }

  private static long decisions(QuizPromptStatsData stats) {
    return stats.getAdminApproved() + stats.getAdminRejected();
  }

  private static QuizPromptData toData(QuizPromptEntity p, QuizPromptStatsData stats) {
    return QuizPromptData.builder()
        .id(p.getId())
        .key(p.getKey())
        .version(p.getVersion())
        .name(p.getName())
        .type(p.getType())
        .promptText(p.getPromptText())
        .topics(p.getTopics() == null ? "" : p.getTopics())
        .active(p.isActive())
        .autoRemoved(p.isAutoRemoved())
        .createdBy(p.getCreatedBy() == null ? null : p.getCreatedBy().getId())
        .stats(p.getType() == QuizPromptType.GENERATOR && stats == null ? emptyStats() : stats)
        .build();
  }

  private static long count(Object value) {
    return value == null ? 0 : ((Number) value).longValue();
  }

  /** A comma-separated list with each topic trimmed, no blanks or repeats, in the order given. */
  private static String cleanTopics(String topics) {
    if (topics == null) {
      return "";
    }
    return Arrays.stream(topics.split(","))
        .map(String::trim)
        .filter(t -> !t.isEmpty())
        .distinct()
        .collect(Collectors.joining(", "));
  }

  private static DownstreamServiceException badRequest(String message) {
    return new DownstreamServiceException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
  }

  private static DownstreamServiceException notFound(String what) {
    return new DownstreamServiceException(
        HttpStatus.NOT_FOUND, "NOT_FOUND", "Unknown quiz prompt: " + what);
  }
}
