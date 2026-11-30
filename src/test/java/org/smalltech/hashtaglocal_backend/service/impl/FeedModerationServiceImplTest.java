package org.smalltech.hashtaglocal_backend.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.FeedPostContentEntity;
import org.smalltech.hashtaglocal_backend.entity.FeedPostEntity;
import org.smalltech.hashtaglocal_backend.model.AiCategory;
import org.smalltech.hashtaglocal_backend.model.AiVerdict;
import org.smalltech.hashtaglocal_backend.model.FeedPostStatus;
import org.smalltech.hashtaglocal_backend.repository.FeedModerationRepository;
import org.smalltech.hashtaglocal_backend.repository.FeedPostRepository;
import org.smalltech.hashtaglocal_backend.service.FeedModerationClient;
import org.smalltech.hashtaglocal_backend.service.FeedModerationClient.ModerationResult;
import org.smalltech.hashtaglocal_backend.service.FeedService;
import org.smalltech.hashtaglocal_backend.service.ai.AiDeferredException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class FeedModerationServiceImplTest {

  private static final long POST_ID = 7L;
  private static final ModerationResult ALLOW =
      new ModerationResult(AiVerdict.ALLOW, AiCategory.NONE, 0.9, "Civic update.", "claude/m");

  /** Tracks whether a transaction is open, and records it at each AI call. */
  private static class FakeTransactions implements PlatformTransactionManager {
    int open;
    int begun;

    @Override
    public TransactionStatus getTransaction(TransactionDefinition definition) {
      open++;
      begun++;
      return new SimpleTransactionStatus();
    }

    @Override
    public void commit(TransactionStatus status) {
      open--;
    }

    @Override
    public void rollback(TransactionStatus status) {
      open--;
    }
  }

  private final FeedPostRepository repository = mock(FeedPostRepository.class);
  private final FeedModerationRepository moderations = mock(FeedModerationRepository.class);
  private final FeedService feedService = mock(FeedService.class);
  private final FakeTransactions transactions = new FakeTransactions();
  private final List<Integer> openDuringAiCall = new ArrayList<>();
  private FeedPostEntity post;
  private ModerationResult nextResult = ALLOW;
  private RuntimeException nextFailure;
  private Runnable duringAiCall = () -> {};
  private final List<Runnable> queued = new ArrayList<>();
  private static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");

  private final FeedModerationClient client =
      (text, url, title) -> {
        openDuringAiCall.add(transactions.open);
        duringAiCall.run();
        if (nextFailure != null) {
          throw nextFailure;
        }
        return nextResult;
      };

  // The executor only queues, so a test can check what ran on the scheduler thread itself.
  private final FeedModerationServiceImpl service =
      new FeedModerationServiceImpl(
          repository,
          moderations,
          client,
          feedService,
          transactions,
          queued::add,
          Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void setUp() {
    ReflectionTestUtils.setField(service, "enabled", true);
    post =
        FeedPostEntity.builder()
            .id(POST_ID)
            .status(FeedPostStatus.PENDING_AI)
            .content(FeedPostContentEntity.builder().text("Road blocked near the market").build())
            .build();
    when(repository.findById(POST_ID)).thenAnswer(inv -> Optional.of(post));
    when(repository.findByIdForUpdate(POST_ID)).thenAnswer(inv -> Optional.of(post));
  }

  @Test
  void callsTheAiWithNoTransactionOpen() {
    service.moderate(POST_ID);

    assertEquals(List.of(0), openDuringAiCall);
    assertEquals(2, transactions.begun, "one to read the post, one to write the verdict");
    assertEquals(0, transactions.open);
    verify(feedService).markPublished(post);
  }

  @Test
  void flagsThePostWhenTheAiFails() {
    nextFailure = new IllegalStateException("AI down");

    service.moderate(POST_ID);

    assertEquals(FeedPostStatus.FLAGGED, post.getStatus());
    assertEquals(AiVerdict.UNCERTAIN, post.getModeration().getAiVerdict());
    verify(repository).save(post);
  }

  @Test
  void dropsTheVerdictWhenThePostMovedOnDuringTheAiCall() {
    // e.g. an admin hid it while the AI was still working
    duringAiCall = () -> post.setStatus(FeedPostStatus.ADMIN_HIDDEN);

    service.moderate(POST_ID);

    assertEquals(FeedPostStatus.ADMIN_HIDDEN, post.getStatus());
    assertNull(post.getModeration());
    verify(feedService, never()).markPublished(any());
    verify(repository, never()).save(any());
  }

  @Test
  void writesTheVerdictThroughTheRowLock() {
    service.moderate(POST_ID);

    verify(repository).findByIdForUpdate(POST_ID);
  }

  @Test
  void leavesThePostPendingWhenTheAiCallIsDeferred() {
    nextFailure = new AiDeferredException("queue full");

    service.moderate(POST_ID);

    assertEquals(FeedPostStatus.PENDING_AI, post.getStatus(), "the sweeper retries it later");
    assertNull(post.getModeration());
    assertEquals(1, transactions.begun, "no verdict transaction");
  }

  @Test
  void aSecondWorkerSkipsAPostAlreadyBeingModerated() {
    // e.g. the sweeper picks the post up while the create listener is still waiting on the AI
    duringAiCall = () -> service.moderate(POST_ID);

    service.moderate(POST_ID);

    assertEquals(1, openDuringAiCall.size(), "only one AI call for the post");
    verify(feedService).markPublished(post);
  }

  @Test
  void flagsWithoutCallingTheAiOnceTheDailyCapIsReached() {
    ReflectionTestUtils.setField(service, "maxAiCallsPerDay", 3);
    when(moderations.countByEvaluatedAtGreaterThanEqualAndAiModelIsNotNull(
            LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).toLocalDate().atStartOfDay()))
        .thenReturn(3L);

    service.moderate(POST_ID);

    assertEquals(List.of(), openDuringAiCall, "the AI quota is kept for quizzes");
    assertEquals(FeedPostStatus.FLAGGED, post.getStatus());
    assertEquals(FeedModerationServiceImpl.DAILY_CAP_REASON, post.getModeration().getAiReason());
  }

  @Test
  void callsTheAiWhileUnderTheDailyCap() {
    ReflectionTestUtils.setField(service, "maxAiCallsPerDay", 3);
    when(moderations.countByEvaluatedAtGreaterThanEqualAndAiModelIsNotNull(any())).thenReturn(2L);

    service.moderate(POST_ID);

    assertEquals(List.of(0), openDuringAiCall);
    verify(feedService).markPublished(post);
  }

  @Test
  void noCapByDefault() {
    service.moderate(POST_ID);

    verify(moderations, never()).countByEvaluatedAtGreaterThanEqualAndAiModelIsNotNull(any());
    assertEquals(List.of(0), openDuringAiCall);
  }

  @Test
  void skipsAPostThatIsNoLongerPending() {
    post.setStatus(FeedPostStatus.PUBLISHED);

    service.moderate(POST_ID);

    assertEquals(List.of(), openDuringAiCall);
  }

  @Test
  void flagsWithoutCallingTheAiWhenModerationIsOff() {
    ReflectionTestUtils.setField(service, "enabled", false);

    service.moderate(POST_ID);

    assertEquals(List.of(), openDuringAiCall);
    assertEquals(FeedPostStatus.FLAGGED, post.getStatus());
  }

  @Test
  void truncatesAnOverLongReasonToFitTheColumn() {
    nextResult =
        new ModerationResult(AiVerdict.BLOCK, AiCategory.SPAM, 0.8, "x".repeat(1500), "claude/m");

    service.moderate(POST_ID);

    assertEquals(
        FeedModerationServiceImpl.MAX_REASON_CHARS, post.getModeration().getAiReason().length());
    assertEquals(FeedPostStatus.AI_BLOCKED, post.getStatus());
  }

  @Test
  void sweeperHandsStuckPostsToTheExecutorInsteadOfModeratingOnItsThread() {
    when(repository.findByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
            any(FeedPostStatus.class), any(LocalDateTime.class), any(Pageable.class)))
        .thenReturn(List.of(post));

    service.sweepStuck();

    assertEquals(List.of(), openDuringAiCall, "nothing waits for the AI on the scheduler thread");
    assertEquals(1, queued.size());

    queued.get(0).run();
    assertEquals(List.of(0), openDuringAiCall);
    verify(feedService).markPublished(post);
  }

  @Test
  void sweeperOnlyRetriesPostsOlderThanTheStuckAge() {
    service.sweepStuck();

    verify(repository)
        .findByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
            FeedPostStatus.PENDING_AI,
            LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)
                .minus(FeedModerationServiceImpl.STUCK_AFTER),
            PageRequest.of(0, FeedModerationServiceImpl.SWEEP_BATCH));
  }
}
