package org.smalltech.hashtaglocal_backend.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.FeedModerationEntity;
import org.smalltech.hashtaglocal_backend.entity.FeedPostContentEntity;
import org.smalltech.hashtaglocal_backend.entity.FeedPostEntity;
import org.smalltech.hashtaglocal_backend.model.AdminModerationAction;
import org.smalltech.hashtaglocal_backend.model.AiCategory;
import org.smalltech.hashtaglocal_backend.model.AiVerdict;
import org.smalltech.hashtaglocal_backend.model.FeedPostStatus;
import org.smalltech.hashtaglocal_backend.repository.FeedPostRepository;
import org.smalltech.hashtaglocal_backend.service.FeedModerationClient;
import org.smalltech.hashtaglocal_backend.service.FeedModerationService;
import org.smalltech.hashtaglocal_backend.service.FeedService;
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

  private final FeedPostRepository feedPostRepository;
  private final FeedModerationClient moderationClient;
  private final FeedService feedService;
  private final TransactionTemplate transactionTemplate;

  @Value("${feed.moderation.enabled:true}")
  private boolean enabled;

  public FeedModerationServiceImpl(
      FeedPostRepository feedPostRepository,
      FeedModerationClient moderationClient,
      FeedService feedService,
      PlatformTransactionManager transactionManager) {
    this.feedPostRepository = feedPostRepository;
    this.moderationClient = moderationClient;
    this.feedService = feedService;
    // REQUIRES_NEW: each step commits on its own, even if a caller is inside a transaction.
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public void moderate(Long feedPostId) {
    // 1. Short transaction: read what the AI needs (or flag straight away when moderation is off).
    PostText post = transactionTemplate.execute(status -> readPending(feedPostId));
    if (post == null) {
      return;
    }

    // 2. No transaction: ask the AI. A failure becomes a null result, i.e. FLAGGED.
    FeedModerationClient.ModerationResult result;
    try {
      result = moderationClient.classify(post.text(), post.url(), post.title());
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
      transition(post, FeedPostStatus.FLAGGED, null);
      return null;
    }
    FeedPostContentEntity content = post.getContent();
    return content == null
        ? new PostText(null, null, null)
        : new PostText(content.getText(), content.getUrl(), content.getTitle());
  }

  /** Records {@code result} (null = AI failed, so FLAGGED) if the post is still PENDING_AI. */
  private void applyVerdict(Long feedPostId, FeedModerationClient.ModerationResult result) {
    FeedPostEntity post = feedPostRepository.findById(feedPostId).orElse(null);
    if (post == null || post.getStatus() != FeedPostStatus.PENDING_AI) {
      // Deleted, acted on by an admin, or moderated by another worker during the AI call.
      log.info("Feed post {} is no longer pending; AI verdict not applied", feedPostId);
      return;
    }
    if (result == null) {
      transition(post, FeedPostStatus.FLAGGED, null);
      return;
    }
    FeedPostStatus newStatus =
        switch (result.verdict()) {
          case ALLOW -> FeedPostStatus.PUBLISHED;
          case BLOCK -> FeedPostStatus.AI_BLOCKED;
          case UNCERTAIN -> FeedPostStatus.FLAGGED;
        };
    transition(post, newStatus, result);
  }

  private void transition(
      FeedPostEntity post, FeedPostStatus newStatus, FeedModerationClient.ModerationResult r) {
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
      mod.setAiReason("Moderation unavailable — flagged for human review");
    }
    mod.setEvaluatedAt(LocalDateTime.now());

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
   * Retry sweeper: re-process posts stuck in PENDING_AI (e.g. after a crash). Not transactional:
   * only the ids are read here, and {@link #moderate} opens its own short transactions, so no
   * connection is held across the AI calls.
   */
  @Scheduled(fixedDelayString = "${feed.moderation.sweeper-delay-ms:60000}")
  public void sweepStuck() {
    List<Long> stuck =
        feedPostRepository.findByStatus(FeedPostStatus.PENDING_AI, PageRequest.of(0, 20)).stream()
            .map(FeedPostEntity::getId)
            .toList();
    for (Long id : stuck) {
      moderate(id);
    }
  }
}
