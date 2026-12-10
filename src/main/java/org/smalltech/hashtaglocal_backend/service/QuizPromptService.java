package org.smalltech.hashtaglocal_backend.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The quiz prompts: which one writes the next quiz, which one checks it, how each one has done, and
 * the ops-portal edits (create, new version, in or out of the rotation).
 */
@Service
@RequiredArgsConstructor
public class QuizPromptService {

  /** The topics a prompt with {topicBank} uses until it has a list of its own. */
  public static final String TOPICS =
      "History, Geography, Food, Festivals, Landmarks, Civic life, Famous people";

  private static final int MAX_KEY_LENGTH = 30;

  private final QuizPromptRepository promptRepository;
  private final QuizRepository quizRepository;
  private final UserRepository userRepository;

  // ------------------------------------------------------------ generation

  /**
   * The generator prompt for the next try at a locality's quiz; empty when none is in the rotation.
   *
   * <p>It skips the prompts in {@code tried} (keys already tried for this quiz), so one generation
   * run gives every prompt a turn before any goes again; once all have been tried, any may be
   * picked. Among the rest, with N prompts in the rotation, it picks at random among those not used
   * by the locality's last N-1 quizzes, so prompts take turns across runs too. Nothing is stored
   * for this: the quizzes are the history.
   */
  @Transactional(readOnly = true)
  public Optional<QuizPromptEntity> pickGenerator(Long localityId, Set<String> tried) {
    List<QuizPromptEntity> rotation =
        promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR);
    if (rotation.isEmpty()) {
      return Optional.empty();
    }
    List<QuizPromptEntity> untried =
        rotation.stream().filter(p -> !tried.contains(p.getKey())).toList();
    List<QuizPromptEntity> pool = untried.isEmpty() ? rotation : untried;
    if (pool.size() == 1) {
      return Optional.of(pool.get(0));
    }
    Set<String> recent =
        new HashSet<>(
            quizRepository.recentPromptKeys(localityId, PageRequest.of(0, rotation.size() - 1)));
    // At most N-1 prompts are recent, so with nothing tried at least one is left. When some were
    // tried, the untried ones may all be recent: then any untried one will do.
    List<QuizPromptEntity> fresh = pool.stream().filter(p -> !recent.contains(p.getKey())).toList();
    List<QuizPromptEntity> candidates = fresh.isEmpty() ? pool : fresh;
    return Optional.of(candidates.get(ThreadLocalRandom.current().nextInt(candidates.size())));
  }

  /** How many generator prompts are in the rotation. */
  @Transactional(readOnly = true)
  public int generatorCount() {
    return promptRepository.findByTypeAndActiveTrue(QuizPromptType.GENERATOR).size();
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
    Map<String, QuizPromptStatsData> results = results();
    List<QuizPromptData> prompts =
        new ArrayList<>(
            promptRepository.findLatestOfType(QuizPromptType.GENERATOR.name()).stream()
                .map(p -> toData(p, results.get(p.getKey())))
                .toList());
    // Best overall rate first, on whatever data there is; prompts with no rate yet go last.
    prompts.sort(
        Comparator.comparing(
                (QuizPromptData p) -> p.getStats().getOverallRate(),
                Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(QuizPromptData::getName));

    String best =
        prompts.stream()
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
        .evaluator(evaluator)
        .build();
  }

  /**
   * Every version of one prompt, newest first. Results are kept for the prompt as a whole, not per
   * version, so the versions carry none.
   */
  @Transactional(readOnly = true)
  public List<QuizPromptData> versions(String key) {
    List<QuizPromptEntity> versions = promptRepository.findByKeyOrderByVersionDesc(key);
    if (versions.isEmpty()) {
      throw notFound(key);
    }
    return versions.stream()
        .map(
            p -> {
              QuizPromptData data = toData(p, null);
              data.setStats(null);
              return data;
            })
        .toList();
  }

  /** Why one prompt's quizzes were rejected, split by the evaluator and by admins. */
  @Transactional(readOnly = true)
  public List<QuizRejectionReasonData> rejectionReasons(String key) {
    if (!promptRepository.existsByKey(key)) {
      throw notFound(key);
    }
    return quizRepository.rejectionReasonsForPrompt(key).stream()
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
   * replaces. Results stay with the prompt. A new name or topic list alone is saved in place.
   */
  @Transactional
  public QuizPromptData update(
      String key, String name, String text, String topics, Long adminUserId) {
    QuizPromptEntity latest =
        promptRepository.findFirstByKeyOrderByVersionDesc(key).orElseThrow(() -> notFound(key));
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
                .createdBy(userRepository.getReferenceById(adminUserId))
                .build());
    return toData(saved, statsOf(saved));
  }

  /** Adds a generator prompt to the rotation or removes it. */
  @Transactional
  public QuizPromptData setRotation(String key, boolean active) {
    QuizPromptEntity latest =
        promptRepository.findFirstByKeyOrderByVersionDesc(key).orElseThrow(() -> notFound(key));
    if (latest.getType() != QuizPromptType.GENERATOR) {
      throw new DownstreamServiceException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Only generator prompts can be added to or removed from the rotation.");
    }
    latest.setActive(active);
    QuizPromptEntity saved = promptRepository.save(latest);
    return toData(saved, statsOf(saved));
  }

  // -------------------------------------------------------------- helpers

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

  /** Results by prompt key, with the rates worked out. */
  private Map<String, QuizPromptStatsData> results() {
    Map<String, QuizPromptStatsData> results = new HashMap<>();
    for (Object[] row : quizRepository.promptResults()) {
      results.put(
          (String) row[0],
          stats(count(row[1]), count(row[2]), count(row[3]), count(row[4]), count(row[5])));
    }
    return results;
  }

  private QuizPromptStatsData statsOf(QuizPromptEntity prompt) {
    if (prompt.getType() != QuizPromptType.GENERATOR) {
      return null;
    }
    QuizPromptStatsData found = results().get(prompt.getKey());
    return found != null ? found : emptyStats();
  }

  private static QuizPromptStatsData emptyStats() {
    return stats(0, 0, 0, 0, 0);
  }

  static QuizPromptStatsData stats(
      long generated, long llmRejected, long adminApproved, long adminRejected, long pending) {
    long llmApproved = generated - llmRejected;
    Double llmRate = generated == 0 ? null : (double) llmApproved / generated;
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
        .llmApproveRate(llmRate)
        .adminApproveRate(adminRate)
        .overallRate(overall)
        .build();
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
