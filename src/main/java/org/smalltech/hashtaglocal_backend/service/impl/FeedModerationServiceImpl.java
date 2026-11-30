package org.smalltech.hashtaglocal_backend.service.impl;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.FeedModerationEntity;
import org.smalltech.hashtaglocal_backend.entity.FeedPostContentEntity;
import org.smalltech.hashtaglocal_backend.entity.FeedPostEntity;
import org.smalltech.hashtaglocal_backend.model.AdminModerationAction;
import org.smalltech.hashtaglocal_backend.model.AiCategory;
import org.smalltech.hashtaglocal_backend.model.AiVerdict;
import org.smalltech.hashtaglocal_backend.model.FeedPostStatus;
import org.smalltech.hashtaglocal_backend.repository.FeedModerationRepository;
import org.smalltech.hashtaglocal_backend.repository.FeedPostRepository;
import org.smalltech.hashtaglocal_backend.service.FeedModerationClient;
import org.smalltech.hashtaglocal_backend.service.FeedModerationService;
import org.smalltech.hashtaglocal_backend.service.FeedService;
import org.smalltech.hashtaglocal_backend.service.ai.AiDeferredException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs AI moderation for feed posts and transitions their status. Fail-safe: any AI error/timeout
 * moves the post to {@code FLAGGED} (human review), never auto-publishes. See FEED_DESIGN.md §8.
 *
 * <p>The AI call runs <em>outside</em> any database transaction: the post is read in one short
 * transaction and the verdict written in another. The AI can take many seconds (and longer when
 * rate limited), and holding a pooled connection for all of that would let a burst of posts starve
 * the rest of the app of connections.
 */
@Service
@Slf4j
public class FeedModerationServiceImpl implements FeedModerationService {

  /** Fits {@code feed_moderation.ai_reason}. */
  static final int MAX_REASON_CHARS = 1000;

  /** Fits {@code feed_moderation.ai_model}. */
  static final int MAX_MODEL_CHARS = 100;

  /** What the AI needs from the post, read before the AI call so no entity is used after it. */
  private record PostText(String text, String url, String title) {}

  /**
   * The sweeper only retries posts at least this old, so it does not race the create listener for a
   * post that is just waiting its turn for the AI.
   */
  static final Duration STUCK_AFTER = Duration.ofMinutes(5);

  static final int SWEEP_BATCH = 20;

  static final String UNAVAILABLE_REASON = "Moderation unavailable — flagged for human review";
  static final String DAILY_CAP_REASON =
      "Daily AI moderation limit reached — flagged for human review";

  private final FeedPostRepository feedPostRepository;
  private final FeedModerationRepository feedModerationRepository;
  private final FeedModerationClient moderationClient;
  private final FeedService feedService;
  private final TransactionTemplate transactionTemplate;
  private final Executor executor;
  private final Clock clock;
  private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

  @Value("${feed.moderation.enabled:true}")
  private boolean enabled;

  /**
   * Most AI moderation verdicts per day (0 = no cap), so posts cannot use up the AI quota that
   * quizzes and the bulletin need. Over the cap, posts are flagged for human review.
   */
  @Value("${feed.moderation.max-ai-calls-per-day:0}")
  private int maxAiCallsPerDay;

  @Autowired
  public FeedModerationServiceImpl(
      FeedPostRepository feedPostRepository,
      FeedModerationRepository feedModerationRepository,
      FeedModerationClient moderationClient,
      FeedService feedService,
      PlatformTransactionManager transactionManager,
      @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> executor) {
    this(
        feedPostRepository,
        feedModerationRepository,
        moderationClient,
        feedService,
        transactionManager,
        // Without Spring Boot's executor, run inline (still correct, just on the caller's thread).
        executor.getIfAvailable(() -> Runnable::run),
        Clock.systemDefaultZone());
  }

  FeedModerationServiceImpl(
      FeedPostRepository feedPostRepository,
      FeedModerationRepository feedModerationRepository,
      FeedModerationClient moderationClient,
      FeedService feedService,
      PlatformTransactionManager transactionManager,
      Executor executor,
      Clock clock) {
    this.feedPostRepository = feedPostRepository;
    this.feedModerationRepository = feedModerationRepository;
    this.moderationClient = moderationClient;
    this.feedService = feedService;
    this.executor = executor;
    this.clock = clock;
    // REQUIRES_NEW: each step commits on its own, even if a caller is inside a transaction.
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public void moderate(Long feedPostId) {
    // One worker per post on this instance (the create listener and the sweeper can overlap);
    // across instances, the row lock in applyVerdict keeps the verdict from being applied twice.
    if (!inFlight.add(feedPostId)) {
      log.debug("Feed post {} is already being moderated", feedPostId);
      return;
    }
    try {
      moderateOnce(feedPostId);
    } finally {
      inFlight.remove(feedPostId);
    }
  }

  private void moderateOnce(Long feedPostId) {
    // 1. Short transaction: read what the AI needs (or flag straight away when moderation is off).
    PostText post = transactionTemplate.execute(status -> readPending(feedPostId));
    if (post == null) {
      return;
    }

    // 2. No transaction: ask the AI. A failure becomes a null result, i.e. FLAGGED.
    FeedModerationClient.ModerationResult result;
    try {
      result = moderationClient.classify(post.text(), post.url(), post.title());
    } catch (AiDeferredException e) {
      // The AI was not called (queue full, or shutting down): nothing is wrong with the post or
      // the provider, so leave it PENDING_AI for the sweeper rather than flag it.
      log.info("AI moderation for feed post {} deferred: {}", feedPostId, e.getMessage());
      return;
    } catch (Exception e) {
      log.warn(
          "AI moderation failed for feed post {} — flagging for review: {}",
          feedPostId,
          e.toString());
      result = null;
    }

    // 3. Short transaction: write the verdict, unless the post moved on while the AI was working.
    FeedModerationClient.ModerationResult verdict = result;
    transactionTemplate.executeWithoutResult(status -> applyVerdict(feedPostId, verdict));
  }

  /** The post's text when it still needs moderation; null when there is nothing to do. */
  private PostText readPending(Long feedPostId) {
    FeedPostEntity post = feedPostRepository.findById(feedPostId).orElse(null);
    if (post == null || post.getStatus() != FeedPostStatus.PENDING_AI) {
      return null; // already handled, or gone
    }
    if (!enabled) {
      // Moderation disabled (e.g. local dev without a key) — flag for human review rather than
      // auto-publishing.
      transition(post, FeedPostStatus.FLAGGED, null, UNAVAILABLE_REASON);
      return null;
    }
    if (dailyCapReached()) {
      // Keep the rest of the day's AI quota for quizzes and the bulletin.
      log.info(
          "Daily AI moderation cap ({}) reached; flagging feed post {}",
          maxAiCallsPerDay,
          feedPostId);
      transition(post, FeedPostStatus.FLAGGED, null, DAILY_CAP_REASON);
      return null;
    }
    FeedPostContentEntity content = post.getContent();
    return content == null
        ? new PostText(null, null, null)
        : new PostText(content.getText(), content.getUrl(), content.getTitle());
  }

  /** Records {@code result} (null = AI failed, so FLAGGED) if the post is still PENDING_AI. */
  private void applyVerdict(Long feedPostId, FeedModerationClient.ModerationResult result) {
    // Row lock: a second worker (e.g. on another instance) waits here, then sees the new status.
    FeedPostEntity post = feedPostRepository.findByIdForUpdate(feedPostId).orElse(null);
    if (post == null || post.getStatus() != FeedPostStatus.PENDING_AI) {
      // Deleted, acted on by an admin, or moderated by another worker during the AI call.
      log.info("Feed post {} is no longer pending; AI verdict not applied", feedPostId);
      return;
    }
    if (result == null) {
      transition(post, FeedPostStatus.FLAGGED, null, UNAVAILABLE_REASON);
      return;
    }
    FeedPostStatus newStatus =
        switch (result.verdict()) {
          case ALLOW -> FeedPostStatus.PUBLISHED;
          case BLOCK -> FeedPostStatus.AI_BLOCKED;
          case UNCERTAIN -> FeedPostStatus.FLAGGED;
        };
    transition(post, newStatus, result, null);
  }

  /**
   * Whether today's AI verdicts have reached {@code feed.moderation.max-ai-calls-per-day} (0 = no
   * cap). Counted from the database, so it holds across restarts and instances; two workers
   * checking at the same moment can go one or two over.
   */
  private boolean dailyCapReached() {
    if (maxAiCallsPerDay <= 0) {
      return false;
    }
    LocalDateTime startOfDay = LocalDate.now(clock).atStartOfDay();
    return feedModerationRepository.countByEvaluatedAtGreaterThanEqualAndAiModelIsNotNull(
            startOfDay)
        >= maxAiCallsPerDay;
  }

  /**
   * Records the outcome on the post. {@code r} is the AI verdict; when null (no AI verdict), the
   * post is recorded as UNCERTAIN with {@code noVerdictReason}.
   */
  private void transition(
      FeedPostEntity post,
      FeedPostStatus newStatus,
      FeedModerationClient.ModerationResult r,
      String noVerdictReason) {
    FeedModerationEntity mod = post.getModeration();
    if (mod == null) {
      mod =
          FeedModerationEntity.builder().post(post).adminAction(AdminModerationAction.NONE).build();
      post.setModeration(mod);
    }
    if (r != null) {
      mod.setAiVerdict(r.verdict());
      mod.setAiCategory(r.category());
      mod.setAiConfidence(r.confidence());
      // Model text has no length limit; an over-long value would fail the write.
      mod.setAiReason(truncate(r.reason(), MAX_REASON_CHARS));
      mod.setAiModel(truncate(r.model(), MAX_MODEL_CHARS));
    } else {
      mod.setAiVerdict(AiVerdict.UNCERTAIN);
      mod.setAiCategory(AiCategory.NONE);
      mod.setAiReason(noVerdictReason);
    }
    mod.setEvaluatedAt(LocalDateTime.now(clock));

    // The post just went live (it was PENDING_AI); FeedService saves it and sends the push.
    if (newStatus == FeedPostStatus.PUBLISHED) {
      feedService.markPublished(post);
    } else {
      post.setStatus(newStatus);
      feedPostRepository.save(post);
    }
  }

  private static String truncate(String value, int max) {
    return value == null || value.length() <= max ? value : value.substring(0, max);
  }

  /**
   * Retry sweeper: re-process posts stuck in PENDING_AI for at least {@link #STUCK_AFTER} (e.g.
   * after a crash, or a deferral because the AI queue was full). It only reads the ids and hands
   * each post to the background executor, so the scheduler thread (shared with every other
   * {@code @Scheduled} job) is never held while posts wait for the AI. Posts already being
   * moderated are skipped by {@link #moderate}.
   */
  @Scheduled(fixedDelayString = "${feed.moderation.sweeper-delay-ms:60000}")
  public void sweepStuck() {
    LocalDateTime cutoff = LocalDateTime.now(clock).minus(STUCK_AFTER);
    List<Long> stuck =
        feedPostRepository
            .findByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
                FeedPostStatus.PENDING_AI, cutoff, PageRequest.of(0, SWEEP_BATCH))
            .stream()
            .map(FeedPostEntity::getId)
            .filter(id -> !inFlight.contains(id))
            .toList();
    for (Long id : stuck) {
      executor.execute(
          () -> {
            try {
              moderate(id);
            } catch (Exception e) {
              log.warn("Sweeper could not moderate feed post {}: {}", id, e.toString());
            }
          });
    }
  }
}
