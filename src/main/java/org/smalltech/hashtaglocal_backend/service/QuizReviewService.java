package org.smalltech.hashtaglocal_backend.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.entity.QuizPromptEntity;
import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.smalltech.hashtaglocal_backend.mapper.BulletinViewMapper;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectSubReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;
import org.smalltech.hashtaglocal_backend.model.response.AdminQuizData;
import org.smalltech.hashtaglocal_backend.model.response.QueuedQuizCountData;
import org.smalltech.hashtaglocal_backend.model.response.QuizLocalityData;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizPromptRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin review of AI-generated quizzes (#local Quiz Automation, "Flows 1-3"): generate, list the
 * pending ones, then approve (to QUEUED) or reject (with a reason). Rejecting also generates a
 * replacement quiz for the same locality.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class QuizReviewService {

  private final QuizRepository quizRepository;
  private final QuizPromptRepository promptRepository;
  private final UserRepository userRepository;
  private final LocalityRepository localityRepository;
  private final QuizGenerationService quizGenerationService;

  /**
   * Generates one PENDING quiz per saved-user locality, or only for {@code hashtag} if given.
   *
   * <p>A temporary AI failure (rate limit, outage) skips that locality and moves on, so one blip
   * does not lose the whole batch; it is thrown only when no quiz was generated at all. A config
   * failure (bad key, unknown model, used-up quota) is thrown at once: every other locality would
   * fail the same way.
   */
  public List<AdminQuizData> generate(String hashtag) {
    List<Locality> localities = userRepository.findDistinctUserLocalities();
    if (hashtag != null && !hashtag.isBlank()) {
      localities =
          localities.stream().filter(l -> hashtag.equalsIgnoreCase(l.getHashtag())).toList();
      if (localities.isEmpty()) {
        // Not active (no saved users): ops may still generate for it, one hashtag at a time.
        localities =
            localityRepository
                .findByHashtagFlexible(hashtag)
                .map(List::of)
                .orElseThrow(
                    () ->
                        new DownstreamServiceException(
                            HttpStatus.NOT_FOUND,
                            "NOT_FOUND",
                            "No locality with hashtag: " + hashtag));
      }
    }

    Map<String, String> names = promptNames();
    List<AdminQuizData> generated = new ArrayList<>();
    AiProviderException lastTemporaryFailure = null;
    for (Locality locality : localities) {
      try {
        quizGenerationService
            .generatePendingQuiz(locality)
            .map(quiz -> toData(quiz, names))
            .ifPresent(generated::add);
      } catch (AiProviderException e) {
        if (!e.isTemporary()) {
          throw e;
        }
        log.warn("Quiz for {} not generated: {}", locality.getHashtag(), e.getMessage());
        lastTemporaryFailure = e;
      }
    }
    if (generated.isEmpty() && lastTemporaryFailure != null) {
      throw lastTemporaryFailure;
    }
    return generated;
  }

  @Transactional(readOnly = true)
  public List<AdminQuizData> pending() {
    Map<String, String> names = promptNames();
    return quizRepository
        .findByStatusOrderByLocality_HashtagAscCreatedAtAsc(QuizStatus.PENDING)
        .stream()
        .map(quiz -> toData(quiz, names))
        .toList();
  }

  /** The approved quizzes waiting to be published, by hashtag and then oldest first. */
  @Transactional(readOnly = true)
  public List<AdminQuizData> queued() {
    Map<String, String> names = promptNames();
    return quizRepository
        .findByStatusOrderByLocality_HashtagAscCreatedAtAsc(QuizStatus.QUEUED)
        .stream()
        .map(quiz -> toData(quiz, names))
        .toList();
  }

  /**
   * Every locality, for the Generate tab: the active ones (a user saved it) first, then the rest,
   * each group by hashtag.
   */
  @Transactional(readOnly = true)
  public List<QuizLocalityData> generationLocalities() {
    Set<Long> activeIds =
        userRepository.findDistinctUserLocalities().stream()
            .map(Locality::getId)
            .collect(Collectors.toSet());
    return localityRepository.findAll().stream()
        .map(
            l ->
                QuizLocalityData.builder()
                    .id(l.getId())
                    .name(l.getName())
                    .hashtag(l.getHashtag())
                    .active(activeIds.contains(l.getId()))
                    .build())
        .sorted(
            Comparator.comparing(QuizLocalityData::isActive, Comparator.reverseOrder())
                .thenComparing(QuizLocalityData::getHashtag, String.CASE_INSENSITIVE_ORDER))
        .toList();
  }

  /** Queued quizzes per saved-user locality, including localities with none queued (0). */
  @Transactional(readOnly = true)
  public List<QueuedQuizCountData> queuedCounts() {
    Map<Long, Long> counts = new HashMap<>();
    for (Object[] row : quizRepository.countByLocalityForStatus(QuizStatus.QUEUED)) {
      counts.put((Long) row[0], (Long) row[1]);
    }
    return userRepository.findDistinctUserLocalities().stream()
        .map(
            l ->
                QueuedQuizCountData.builder()
                    .localityId(l.getId())
                    .localityName(l.getName())
                    .hashtag(l.getHashtag())
                    .queued(counts.getOrDefault(l.getId(), 0L))
                    .build())
        .sorted(Comparator.comparing(QueuedQuizCountData::getHashtag))
        .toList();
  }

  /**
   * Quizzes rejected by an admin or by the evaluator (those have no reviewer), most recently
   * rejected first. Optionally filtered by hashtag and reason.
   */
  @Transactional(readOnly = true)
  public List<AdminQuizData> rejected(String hashtag, QuizRejectReason reason) {
    Map<String, String> names = promptNames();
    return quizRepository.findByStatus(QuizStatus.REJECTED).stream()
        .filter(
            quiz ->
                hashtag == null
                    || hashtag.isBlank()
                    || hashtag.equalsIgnoreCase(quiz.getLocality().getHashtag()))
        .filter(quiz -> reason == null || reason == quiz.getRejectionReason())
        .sorted(
            Comparator.comparing(
                QuizReviewService::rejectedAt, Comparator.nullsLast(Comparator.reverseOrder())))
        .map(quiz -> toData(quiz, names))
        .toList();
  }

  /** Approves the given pending quizzes. Ids that are not pending are ignored. */
  @Transactional
  public List<AdminQuizData> approve(List<Long> quizIds, Long adminUserId) {
    LocalDateTime now = LocalDateTime.now();
    Map<String, String> names = promptNames();
    return quizRepository.findAllById(quizIds).stream()
        .filter(quiz -> quiz.getStatus() == QuizStatus.PENDING)
        .map(
            quiz -> {
              quiz.setStatus(QuizStatus.QUEUED);
              review(quiz, adminUserId, now);
              return toData(quiz, names);
            })
        .toList();
  }

  /**
   * Rejects a pending quiz. A note is required when the reason is OTHER, and a sub-reason, if
   * given, must belong to the reason.
   */
  @Transactional
  public AdminQuizData reject(
      Long quizId,
      QuizRejectReason reason,
      QuizRejectSubReason subReason,
      String note,
      Long adminUserId) {
    String cleanNote = note == null || note.isBlank() ? null : note.trim();
    if (reason == QuizRejectReason.OTHER && cleanNote == null) {
      throw new DownstreamServiceException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "A note is required when the reason is Other.");
    }
    if (subReason != null && subReason.reason() != reason) {
      throw new DownstreamServiceException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          subReason + " does not belong to the reason " + reason + ".");
    }
    QuizEntity quiz =
        quizRepository
            .findById(quizId)
            .orElseThrow(
                () ->
                    new DownstreamServiceException(
                        HttpStatus.NOT_FOUND, "NOT_FOUND", "Unknown quiz: " + quizId));
    if (quiz.getStatus() != QuizStatus.PENDING) {
      throw new IllegalStateException("Only pending quizzes can be rejected.");
    }
    quiz.setStatus(QuizStatus.REJECTED);
    quiz.setRejectionReason(reason);
    quiz.setRejectionSubReason(subReason);
    quiz.setRejectionNote(cleanNote);
    review(quiz, adminUserId, LocalDateTime.now());
    // Replacement for the same locality. A failed generation does not undo the rejection; the
    // new question lands in the pending list, or ops can click generate again.
    try {
      quizGenerationService.generatePendingQuiz(quiz.getLocality());
    } catch (AiProviderException e) {
      log.warn(
          "Replacement quiz for {} not generated: {}",
          quiz.getLocality().getHashtag(),
          e.getMessage());
    }
    return toData(quiz, promptNames());
  }

  private void review(QuizEntity quiz, Long adminUserId, LocalDateTime at) {
    quiz.setReviewedBy(userRepository.getReferenceById(adminUserId));
    quiz.setReviewedAt(at);
  }

  /** The evaluator rejects a quiz as it is written, so it has no review time. */
  private static LocalDateTime rejectedAt(QuizEntity quiz) {
    return quiz.getReviewedAt() != null ? quiz.getReviewedAt() : quiz.getCreatedAt();
  }

  /** The name of every generator prompt, by key: one lookup for a whole list of quizzes. */
  private Map<String, String> promptNames() {
    Map<String, String> names = new HashMap<>();
    for (QuizPromptEntity p : promptRepository.findLatestOfType(QuizPromptType.GENERATOR.name())) {
      names.put(p.getKey(), p.getName());
    }
    return names;
  }

  /** Pending and queued quizzes have no bulletin date yet, so the date is left empty. */
  private AdminQuizData toData(QuizEntity quiz, Map<String, String> promptNames) {
    String promptKey = quiz.getQuizPromptKey();
    return AdminQuizData.builder()
        .id(quiz.getId())
        .localityId(quiz.getLocality().getId())
        .localityName(quiz.getLocality().getName())
        .hashtag(quiz.getLocality().getHashtag())
        .question(quiz.getQuestion())
        .options(BulletinViewMapper.optionTexts(quiz))
        .answerOptionIndex(quiz.getAnswerOptionIndex())
        .explanation(quiz.getExplanation())
        .generatedByModel(quiz.getGeneratedByModel())
        .quizPromptKey(promptKey)
        .quizPromptName(promptKey == null ? null : promptNames.get(promptKey))
        .status(quiz.getStatus())
        .rejectionReason(quiz.getRejectionReason())
        .rejectionSubReason(quiz.getRejectionSubReason())
        .rejectionNote(quiz.getRejectionNote())
        .reviewedBy(quiz.getReviewedBy() == null ? null : quiz.getReviewedBy().getId())
        .reviewedAt(quiz.getReviewedAt())
        .createdAt(quiz.getCreatedAt())
        .build();
  }
}
