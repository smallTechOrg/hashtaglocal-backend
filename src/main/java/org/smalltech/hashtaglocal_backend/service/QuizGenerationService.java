package org.smalltech.hashtaglocal_backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectSubReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.springframework.stereotype.Service;

/**
 * Generates one quiz per locality with router0 (via {@link AiClient}) and saves it as PENDING for
 * admin review.
 *
 * <p>Flow per locality:
 *
 * <ol>
 *   <li>Generate a quiz with the LLM. The prompt lists the locality's existing questions (last 100
 *       days) so the model writes a new one, plus any attempts already rejected in this run.
 *   <li>Check it in code: valid JSON, four distinct options, a valid answer index, and not an exact
 *       repeat of an existing question.
 *   <li>Evaluate it with a second LLM call for quality and accuracy only (relevant, interesting,
 *       100% accurate, answer not guessable from the question). Duplicates are handled by the
 *       generation prompt and the code check.
 *   <li>If it passes, save it as PENDING. If not, save it as REJECTED (with no reviewer, which
 *       marks an evaluator rejection) and generate again with another prompt, until every prompt in
 *       the rotation has had a try (at least MIN_ATTEMPTS tries).
 * </ol>
 *
 * <p>Every try picks its generator prompt from {@code quiz_prompts} ({@link QuizPromptService}),
 * one not yet tried for this quiz, so prompts take turns and each quiz records which one wrote it.
 * The built-in prompts below are the fallback when the table has none, e.g. where migrations are
 * off.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class QuizGenerationService {

  private static final int NO_REPEAT_DAYS = 100;

  /** Tries per quiz when the rotation has fewer prompts than this (or none). */
  static final int MIN_ATTEMPTS = 3;

  // Room for the answer plus any thinking the model does first: with too few tokens, the reply
  // comes back empty or cut off and the try is lost.
  private static final int MAX_TOKENS = 4000;
  private static final int EVAL_MAX_TOKENS = 2000;
  private static final int OPTION_COUNT = 4;

  /** Matches a named placeholder such as {locality} in the prompt templates. */
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)}");

  // The built-in generator prompt (Promptv1), used when quiz_prompts has no generator.
  // Placeholders a prompt may use: {locality}, {existingQuizzes} (empty when there are none),
  // {rejectedQuizzes} (empty when there are none), {topicBank} and {requestId}.
  private static final String PROMPT_TEMPLATE =
      """
      Be a quizmaster and write one multiple-choice quiz for the community of {locality} in India.

      Rules:
      - Ask about this place: its history, geography, culture, landmarks, or civic life, or any \
      other topic which is interesting but related to the locality.
      - Exactly four options, all distinct, exactly one correct.
      - answer_index is the 1-based position of the correct option.
      - explanation should be 1-2 highly interesting short sentences about the question and answer.

      {existingQuizzes}

      Reply with ONLY a JSON object, no other text, in this shape:
      {"question": "...", "options": ["...", "...", "...", "..."],
      "answer_index": 1, "explanation": "..."}
      """;

  // The built-in evaluation prompt. Placeholders: {locality}, {quiz}.
  private static final String EVAL_PROMPT_TEMPLATE =
      """
      Be a quiz evaluator and evaluate the quiz on these following criteria:
      - Relevant & High Quality. Should be related to the locality {locality} and should be \
      interesting.
      - Accuracy. The question and answer should be 100% accurate.
      - Not guessable. The correct answer should not be guessable from the question alone, for \
      example because the question contains or hints at the answer, or because the other options \
      are obviously wrong.
      - Not a duplicate. It should not repeat or closely paraphrase any existing question.

      {existingQuizzes}

      This is the quiz:
      {quiz}

      Reply with ONLY a JSON object, no other text, in this shape:
      {"is_evaluation_passed": true, "rejection_reason": null}
      When it fails, rejection_reason is INACCURATE, DUPLICATE, or LOW_QUALITY for anything else (not
      relevant, not interesting, or guessable).
      """;

  /**
   * Added to the end of any evaluator prompt that does not mention rejection_sub_reason itself, so
   * the AI picks a sub-reason without anyone editing the stored prompt. The list is built from
   * {@link QuizRejectSubReason}, the same one admins pick from.
   */
  static final String SUB_REASON_INSTRUCTIONS =
      """
      Also add "rejection_sub_reason" to the JSON object: null when it passes; when it fails, the \
      detail under rejection_reason, one of:
      """
          + Arrays.stream(QuizRejectReason.values())
              .map(
                  reason ->
                      Map.entry(
                          reason,
                          Arrays.stream(QuizRejectSubReason.values())
                              .filter(s -> s.reason() == reason)
                              .map(Enum::name)
                              .collect(Collectors.joining(", "))))
              .filter(line -> !line.getValue().isEmpty())
              .map(line -> "- for " + line.getKey() + ": " + line.getValue())
              .collect(Collectors.joining("\n"));

  private final AiClient aiClient;
  private final QuizRepository quizRepository;
  private final ObjectMapper objectMapper;
  private final QuizPromptService quizPromptService;

  /**
   * Generates and saves one PENDING quiz, or returns empty if no acceptable quiz was produced.
   *
   * <p>Deliberately not {@code @Transactional}, and must not be called inside a transaction: it
   * makes several AI calls (generator and evaluator per try, up to 30s or more), and a transaction
   * would hold a database connection all that time. Each read and save runs in its own short
   * transaction instead, so a quiz the evaluator rejected is kept even if a later try fails.
   *
   * @throws AiProviderException when the provider configured in the Ops Dashboard fails.
   */
  public Optional<QuizEntity> generatePendingQuiz(Locality locality) {
    Optional<GeneratedQuiz> candidate = generateCandidate(locality, recentQuestions(locality));
    if (candidate.isEmpty()) {
      log.warn("No acceptable quiz generated for {}", locality.getHashtag());
      return Optional.empty();
    }
    QuizEntity saved = quizRepository.save(toEntity(locality, candidate.get()));
    log.info("Saved PENDING quiz {} for {}", saved.getId(), locality.getHashtag());
    return Optional.of(saved);
  }

  /**
   * Generates and evaluates quizzes, returning the first one that passes the code checks and the
   * LLM evaluation. Each try uses a prompt not yet tried, so it gives up only once every prompt in
   * the rotation has had a try (and at least MIN_ATTEMPTS tries). The generation prompt lists
   * {@code existingQuestions} plus every question already tried in this run, so each retry asks for
   * something new.
   */
  Optional<GeneratedQuiz> generateCandidate(Locality locality, List<String> existingQuestions) {
    Set<String> existingKeys =
        existingQuestions.stream()
            .map(QuizGenerationService::questionKey)
            .collect(Collectors.toSet());
    List<String> avoid = new ArrayList<>(existingQuestions);
    String hashtag = locality.getHashtag();

    int attempts = Math.max(MIN_ATTEMPTS, quizPromptService.generatorCount());
    // Keys of the prompts tried so far, whatever came of them (even an unreadable reply).
    Set<String> tried = new HashSet<>();
    for (int attempt = 1; attempt <= attempts; attempt++) {
      // Each try picks again, skipping the prompts already tried, so a retry moves on to another.
      Optional<QuizPromptEntity> chosen = quizPromptService.pickGenerator(locality.getId(), tried);
      chosen.map(QuizPromptEntity::getKey).ifPresent(tried::add);
      String template = chosen.map(QuizPromptEntity::getPromptText).orElse(PROMPT_TEMPLATE);
      QuizPromptEntity prompt = chosen.orElse(null);
      String topics = chosen.map(QuizPromptEntity::getTopics).orElse(null);
      Optional<GeneratedQuiz> quiz =
          aiClient
              .complete(buildPrompt(template, locality, avoid, topics), MAX_TOKENS)
              .flatMap(
                  reply ->
                      parse(reply.text())
                          .map(q -> q.withGeneratedBy(reply.generatedBy()).withPrompt(prompt)));
      if (quiz.isEmpty()) {
        log.info("Attempt {} for {}: no valid quiz", attempt, hashtag);
        continue;
      }
      String question = quiz.get().question();
      // Safety net: the model was told not to repeat, but an exact repeat is caught here for free.
      if (existingKeys.contains(questionKey(question))) {
        log.info(
            "Attempt {} for {}: exact repeat of an existing question: {}",
            attempt,
            hashtag,
            question);
        saveRejected(
            locality,
            quiz.get(),
            QuizRejectReason.DUPLICATE,
            QuizRejectSubReason.DUPLICATE_QUIZ,
            null);
        continue;
      }
      Evaluation evaluation = evaluate(locality, quiz.get(), avoid);
      if (evaluation.passed()) {
        log.info("Attempt {} for {}: quiz passed evaluation", attempt, hashtag);
        return quiz;
      }
      log.info(
          "Attempt {} for {}: rejected by evaluation ({}): {}",
          attempt,
          hashtag,
          evaluation.rejectionReason(),
          question);
      if (evaluation.isVerdict()) {
        QuizRejectReason reason = reasonOf(evaluation.rejectionReason());
        saveRejected(
            locality,
            quiz.get(),
            reason,
            subReasonOf(evaluation.rejectionSubReason(), reason),
            noteOf(evaluation));
      }
      // Don't let the next attempt write the same rejected question again.
      avoid.add(question);
    }
    return Optional.empty();
  }

  /**
   * Keeps a quiz the evaluator turned down, as REJECTED with no reviewer, so each prompt's results
   * can count it. It also stays in the no-repeat list. Nothing is saved when the evaluator could
   * not give a verdict: that says nothing about the prompt.
   */
  private void saveRejected(
      Locality locality,
      GeneratedQuiz quiz,
      QuizRejectReason reason,
      QuizRejectSubReason subReason,
      String note) {
    QuizEntity rejected = toEntity(locality, quiz);
    rejected.setStatus(QuizStatus.REJECTED);
    rejected.setRejectionReason(reason);
    rejected.setRejectionSubReason(subReason);
    rejected.setRejectionNote(note);
    quizRepository.save(rejected);
  }

  /**
   * The evaluator's sub-reason as one of ours, or null when it gave none, made one up, or gave one
   * that belongs to a different reason than the one saved.
   */
  static QuizRejectSubReason subReasonOf(String subReason, QuizRejectReason reason) {
    return Arrays.stream(QuizRejectSubReason.values())
        .filter(s -> s.name().equals(subReason) && s.reason() == reason)
        .findFirst()
        .orElse(null);
  }

  /**
   * The evaluator's reason as one of ours, or empty when it made one up. NOT_RELEVANT and
   * GUESSABLE, which a model may still answer with, are low quality.
   */
  private static Optional<QuizRejectReason> knownReason(String reason) {
    if ("NOT_RELEVANT".equals(reason) || "GUESSABLE".equals(reason)) {
      return Optional.of(QuizRejectReason.LOW_QUALITY);
    }
    return Arrays.stream(QuizRejectReason.values())
        .filter(r -> r.name().equals(reason))
        .findFirst();
  }

  /** A made-up reason counts as low quality. */
  private static QuizRejectReason reasonOf(String reason) {
    return knownReason(reason).orElse(QuizRejectReason.LOW_QUALITY);
  }

  /** Keeps what the evaluator actually answered when it is not one of our reasons. */
  private static String noteOf(Evaluation evaluation) {
    String answer = evaluation.rejectionReason();
    return knownReason(answer).isPresent() ? null : "Evaluator: " + answer;
  }

  /**
   * Asks the LLM whether the quiz passes on quality, accuracy and not being a duplicate. An
   * unavailable evaluator or an unreadable reply counts as a fail, so nothing unevaluated reaches
   * the pending list. That includes a temporary failure (rate limit, outage) of the Ops Dashboard
   * connection, so the next attempt can still run; a config failure (bad key, unknown model) is
   * thrown, since every later call would fail too.
   */
  Evaluation evaluate(Locality locality, GeneratedQuiz quiz, List<String> existingQuestions) {
    try {
      return aiClient
          .complete(buildEvaluationPrompt(locality, quiz, existingQuestions), EVAL_MAX_TOKENS)
          .map(reply -> parseEvaluation(reply.text()))
          .orElse(Evaluation.failed("EVALUATOR_UNAVAILABLE"));
    } catch (AiProviderException e) {
      if (!e.isTemporary()) {
        throw e;
      }
      log.warn("Evaluator unavailable for {}: {}", locality.getHashtag(), e.getMessage());
      return Evaluation.failed("EVALUATOR_UNAVAILABLE");
    }
  }

  /**
   * Reads {"is_evaluation_passed": true|false, "rejection_reason": "..."}. Anything that is not a
   * clear JSON {@code true} counts as a fail.
   */
  Evaluation parseEvaluation(String reply) {
    int start = reply.indexOf('{');
    int end = reply.lastIndexOf('}');
    if (start < 0 || end < start) {
      return Evaluation.failed("UNREADABLE_EVALUATION");
    }
    try {
      JsonNode node = objectMapper.readTree(reply.substring(start, end + 1));
      JsonNode passed = node.path("is_evaluation_passed");
      if (passed.isBoolean() && passed.booleanValue()) {
        return new Evaluation(true, null, null);
      }
      String reason = node.path("rejection_reason").asText("").trim();
      String subReason = node.path("rejection_sub_reason").asText("").trim();
      return new Evaluation(
          false,
          reason.isBlank() || "null".equals(reason) ? "UNKNOWN" : reason,
          subReason.isBlank() || "null".equals(subReason) ? null : subReason);
    } catch (JsonProcessingException e) {
      return Evaluation.failed("UNREADABLE_EVALUATION");
    }
  }

  /** The prompt asking the LLM to judge one quiz, against the questions it must not repeat. */
  String buildEvaluationPrompt(
      Locality locality, GeneratedQuiz quiz, List<String> existingQuestions) {
    List<String> o = quiz.options();
    String options =
        IntStream.range(0, o.size())
            .mapToObj(i -> (i + 1) + ". " + o.get(i))
            .collect(Collectors.joining("\n"));
    String quizText =
        "Question: "
            + quiz.question()
            + "\nOptions:\n"
            + options
            + "\nCorrect answer: "
            + quiz.answerOptionIndex()
            + "\nExplanation: "
            + quiz.explanation();
    String template =
        quizPromptService
            .activeEvaluator()
            .map(QuizPromptEntity::getPromptText)
            .orElse(EVAL_PROMPT_TEMPLATE);
    String existing =
        existingQuestions.isEmpty()
            ? ""
            : "These are the existing questions:\n" + bulleted(existingQuestions);
    if (!template.contains("rejection_sub_reason")) {
      template = template.stripTrailing() + "\n" + SUB_REASON_INSTRUCTIONS;
    }
    return fill(
            template,
            Map.of("locality", locality.getName(), "quiz", quizText, "existingQuizzes", existing))
        .replaceAll("\n{3,}", "\n\n");
  }

  /** Parses the model's reply, ignoring any text around the JSON. Empty if a rule is broken. */
  Optional<GeneratedQuiz> parse(String reply) {
    int start = reply.indexOf('{');
    int end = reply.lastIndexOf('}');
    if (start < 0 || end < start) {
      return Optional.empty();
    }
    try {
      return toQuiz(objectMapper.readTree(reply.substring(start, end + 1)));
    } catch (JsonProcessingException e) {
      return Optional.empty();
    }
  }

  /** Checks the parsed JSON against the quality rules and builds the candidate. */
  private Optional<GeneratedQuiz> toQuiz(JsonNode node) {
    String question = node.path("question").asText("").trim();
    String explanation = node.path("explanation").asText("").trim();
    int answerIndex = node.path("answer_index").asInt(0);
    List<String> options = textList(node.path("options"));

    boolean valid =
        !question.isBlank()
            && !explanation.isBlank()
            && options.size() == OPTION_COUNT
            && options.stream().noneMatch(String::isBlank)
            && allDistinct(options)
            && answerIndex >= 1
            && answerIndex <= OPTION_COUNT;
    return valid
        ? Optional.of(new GeneratedQuiz(question, options, answerIndex, explanation, null))
        : Optional.empty();
  }

  /** The built-in generation prompt filled in for {@code locality}. */
  String buildPrompt(Locality locality, List<String> avoidQuestions) {
    return buildPrompt(PROMPT_TEMPLATE, locality, avoidQuestions, null);
  }

  /**
   * Fills a generation prompt: the locality name, the questions to avoid (existing ones and any
   * rejected in this run), the quizzes reviewers rejected, one random topic and a fresh request id.
   * An empty section and its blank line are left out. The rejected quizzes are only looked up when
   * the prompt asks for them. The topic comes from {@code topics}, the prompt's own list; with
   * none, from the default list.
   */
  String buildPrompt(
      String template, Locality locality, List<String> avoidQuestions, String topics) {
    String existing =
        avoidQuestions.isEmpty()
            ? ""
            : "These are the already existing quizzes. Do NOT repeat or closely paraphrase any of"
                + " them:\n"
                + bulleted(avoidQuestions);
    String rejected = template.contains("{rejectedQuizzes}") ? rejectedQuizzes(locality) : "";
    return fill(
            template,
            Map.of(
                "locality",
                locality.getName(),
                "existingQuizzes",
                existing,
                "rejectedQuizzes",
                rejected,
                "topicBank",
                randomTopic(topics),
                "requestId",
                UUID.randomUUID().toString()))
        .replaceAll("\n{3,}", "\n\n");
  }

  /**
   * One topic picked at random from the prompt's comma-separated list, or from the default list
   * when the prompt has none. Called once per try, so a retry can get a different topic.
   */
  static String randomTopic(String topics) {
    String list = topics == null || topics.isBlank() ? QuizPromptService.TOPICS : topics;
    List<String> choices =
        Arrays.stream(list.split(",")).map(String::trim).filter(t -> !t.isEmpty()).toList();
    if (choices.isEmpty()) {
      choices = Arrays.stream(QuizPromptService.TOPICS.split(",")).map(String::trim).toList();
    }
    return choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
  }

  private static String bulleted(List<String> lines) {
    return lines.stream().map(line -> "- " + line).collect(Collectors.joining("\n"));
  }

  /** Quizzes rejected for this locality within the no-repeat window, with the reason for each. */
  private String rejectedQuizzes(Locality locality) {
    LocalDateTime since = LocalDateTime.now().minusDays(NO_REPEAT_DAYS);
    List<QuizEntity> rejected =
        quizRepository.findByLocality_IdAndStatusAndCreatedAtAfter(
            locality.getId(), QuizStatus.REJECTED, since);
    if (rejected == null || rejected.isEmpty()) {
      return "";
    }
    return "These quizzes were rejected, with the reason. Do not make the same mistakes:\n"
        + rejected.stream()
            .map(
                q ->
                    "- "
                        + q.getQuestion()
                        + (q.getRejectionReason() == null
                            ? ""
                            : " (" + q.getRejectionReason() + ")"))
            .collect(Collectors.joining("\n"));
  }

  /**
   * Replaces each {name} in the template with its value, in one pass, so text inside a value (e.g.
   * a model-written question) is never itself treated as a placeholder. Unknown names, and JSON
   * braces like {"question": ...}, are left as they are.
   */
  static String fill(String template, Map<String, String> values) {
    return PLACEHOLDER
        .matcher(template)
        .replaceAll(m -> Matcher.quoteReplacement(values.getOrDefault(m.group(1), m.group())));
  }

  /** Questions created for this locality within the no-repeat window. */
  private List<String> recentQuestions(Locality locality) {
    LocalDateTime since = LocalDateTime.now().minusDays(NO_REPEAT_DAYS);
    return quizRepository.findByLocality_IdAndCreatedAtAfter(locality.getId(), since).stream()
        .map(QuizEntity::getQuestion)
        .toList();
  }

  private static QuizEntity toEntity(Locality locality, GeneratedQuiz quiz) {
    List<String> o = quiz.options();
    return QuizEntity.builder()
        .locality(locality)
        .question(quiz.question())
        .option1(option(o.get(0)))
        .option2(option(o.get(1)))
        .option3(option(o.get(2)))
        .option4(option(o.get(3)))
        .answerOptionIndex(quiz.answerOptionIndex())
        .explanation(quiz.explanation())
        .generatedByModel(quiz.generatedBy())
        .quizPrompt(quiz.prompt())
        .status(QuizStatus.PENDING)
        .build();
  }

  /** Trimmed text of each element in a JSON array; empty if the node is not an array. */
  private static List<String> textList(JsonNode node) {
    if (!node.isArray()) {
      return List.of();
    }
    List<String> values = new ArrayList<>();
    node.forEach(item -> values.add(item.asText("").trim()));
    return values;
  }

  /** True when no two options are the same once normalized. */
  private static boolean allDistinct(List<String> options) {
    return options.stream().map(QuizGenerationService::questionKey).distinct().count()
        == options.size();
  }

  private static Map<String, Object> option(String text) {
    return Map.of("text", text);
  }

  /** Normalizes case, punctuation and spacing, so near-identical questions compare equal. */
  private static String questionKey(String text) {
    return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
  }

  /**
   * The evaluator's verdict on one quiz candidate. {@code rejectionReason} is null when it passed;
   * otherwise INACCURATE, DUPLICATE or LOW_QUALITY from the model, or one of our own codes
   * (EVALUATOR_UNAVAILABLE, UNREADABLE_EVALUATION, UNKNOWN). {@code rejectionSubReason} is the
   * detail the model gave under that reason, as it wrote it, or null.
   */
  record Evaluation(boolean passed, String rejectionReason, String rejectionSubReason) {
    static Evaluation failed(String reason) {
      return new Evaluation(false, reason, null);
    }

    /** True when the evaluator really judged the quiz, rather than being unavailable or garbled. */
    boolean isVerdict() {
      return !passed
          && !"EVALUATOR_UNAVAILABLE".equals(rejectionReason)
          && !"UNREADABLE_EVALUATION".equals(rejectionReason);
    }
  }

  /**
   * A quiz candidate from the AI, before it is saved. {@code generatedBy} is the provider/model
   * that wrote it, e.g. "router0/claude-sonnet-5-5"; {@code prompt} is the prompt that did.
   */
  public record GeneratedQuiz(
      String question,
      List<String> options,
      int answerOptionIndex,
      String explanation,
      String generatedBy,
      QuizPromptEntity prompt) {

    GeneratedQuiz(
        String question,
        List<String> options,
        int answerOptionIndex,
        String explanation,
        String generatedBy) {
      this(question, options, answerOptionIndex, explanation, generatedBy, null);
    }

    GeneratedQuiz withGeneratedBy(String source) {
      return new GeneratedQuiz(question, options, answerOptionIndex, explanation, source, prompt);
    }

    /** The {@code quiz_prompts} row that wrote it; null for the built-in fallback prompt. */
    GeneratedQuiz withPrompt(QuizPromptEntity prompt) {
      return new GeneratedQuiz(
          question, options, answerOptionIndex, explanation, generatedBy, prompt);
    }
  }
}
