package org.smalltech.hashtaglocal_backend.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.service.ai.AiFallbackChain.AiCompletion;
import org.springframework.web.client.RestClient;

class AiFallbackChainTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-11-20T10:00:00Z"));
  private final List<String> calls = new ArrayList<>();
  private final FakeProvider claude = new FakeProvider("anthropic");
  private final FakeProvider groq = new FakeProvider("groq");
  private final FakeProvider gemini = new FakeProvider("gemini");
  private final List<Duration> slept = new ArrayList<>();
  // "Sleeping" just moves the clock on, so cooldowns end without the test really waiting.
  private final AiFallbackChain.Sleeper sleeper =
      duration -> {
        slept.add(duration);
        clock.advance(duration);
      };

  @Test
  void triesBestModelOnEveryKeyThenNextModelThenNextProvider() {
    AiFallbackChain chain =
        chain(
            level("anthropic", "sonnet,haiku", "c1,c2"),
            level("groq", "llama", "g1"),
            level("gemini", "flash", "m1"));
    claude.failAlways(AiResult.failure(AiFailure.TRANSIENT, "down"));
    groq.failAlways(AiResult.failure(AiFailure.TRANSIENT, "down"));
    gemini.answer("m1", "flash", "quiz text");

    Optional<AiCompletion> reply = chain.complete("prompt", 100);

    assertEquals(
        List.of(
            "anthropic:c1:sonnet",
            "anthropic:c2:sonnet",
            "anthropic:c1:haiku",
            "anthropic:c2:haiku",
            "groq:g1:llama",
            "gemini:m1:flash"),
        calls);
    assertEquals("quiz text", reply.orElseThrow().text());
    assertEquals("gemini/flash", reply.orElseThrow().generatedBy());
  }

  @Test
  void stopsAtTheFirstSuccess() {
    AiFallbackChain chain = chain(level("anthropic", "sonnet", "c1,c2"), level("groq", "x", "g1"));
    claude.answer("c1", "sonnet", "from claude");

    assertEquals("anthropic/sonnet", chain.complete("p", 100).orElseThrow().generatedBy());
    assertEquals(List.of("anthropic:c1:sonnet"), calls);
  }

  @Test
  void exhaustedSlotIsSkippedUntilItsCooldownEnds() {
    AiFallbackChain chain = chain(level("groq", "llama", "g1,g2"));
    groq.fail("g1", "llama", AiResult.failure(AiFailure.QUOTA_EXHAUSTED, Duration.ofHours(2), ""));
    groq.answer("g2", "llama", "ok");

    chain.complete("p", 100);
    calls.clear();
    chain.complete("p", 100);
    assertEquals(List.of("groq:g2:llama"), calls, "g1 is cooling down, so it is not called");

    clock.advance(Duration.ofHours(2).plusSeconds(1));
    calls.clear();
    groq.answer("g1", "llama", "back");
    assertEquals("back", chain.complete("p", 100).orElseThrow().text());
    assertEquals(List.of("groq:g1:llama"), calls);
  }

  @Test
  void quotaWithoutRetryAfterUsesTheDefaultCooldown() {
    AiFallbackChain chain = chain(level("groq", "llama", "g1"));
    groq.fail("g1", "llama", AiResult.failure(AiFailure.QUOTA_EXHAUSTED, ""));
    chain.complete("p", 100);

    clock.advance(AiFallbackChain.DEFAULT_QUOTA_COOLDOWN.minusSeconds(1));
    calls.clear();
    chain.complete("p", 100);
    assertTrue(calls.isEmpty());

    clock.advance(Duration.ofSeconds(2));
    chain.complete("p", 100);
    assertEquals(List.of("groq:g1:llama"), calls);
  }

  @Test
  void keyFailureSkipsEveryModelOnThatKey() {
    AiFallbackChain chain = chain(level("anthropic", "sonnet,haiku", "c1,c2"));
    claude.fail("c1", "sonnet", AiResult.keyFailure(AiFailure.QUOTA_EXHAUSTED, "no credit"));
    claude.failAlways(AiResult.failure(AiFailure.TRANSIENT, "down"));

    chain.complete("p", 100);

    // c1 ran out of credit on sonnet, so it is not tried for haiku either.
    assertEquals(
        List.of("anthropic:c1:sonnet", "anthropic:c2:sonnet", "anthropic:c2:haiku"), calls);
  }

  @Test
  void badKeyIsSkippedUntilRestart() {
    AiFallbackChain chain = chain(level("gemini", "flash", "m1,m2"));
    gemini.fail("m1", "flash", AiResult.keyFailure(AiFailure.AUTH_FAILED, "bad key"));
    gemini.answer("m2", "flash", "ok");
    chain.complete("p", 100);

    clock.advance(Duration.ofDays(30));
    calls.clear();
    chain.complete("p", 100);
    assertEquals(List.of("gemini:m2:flash"), calls);
  }

  @Test
  void badRequestSkipsRestOfThatProviderWithoutCooldown() {
    AiFallbackChain chain =
        chain(level("anthropic", "sonnet,haiku", "c1,c2"), level("groq", "llama", "g1"));
    claude.fail("c1", "sonnet", AiResult.failure(AiFailure.BAD_REQUEST, "400"));
    groq.answer("g1", "llama", "ok");

    assertEquals("groq/llama", chain.complete("p", 100).orElseThrow().generatedBy());
    assertEquals(List.of("anthropic:c1:sonnet", "groq:g1:llama"), calls);

    // No cooldown: the next call tries Claude again.
    calls.clear();
    claude.answer("c1", "sonnet", "fixed");
    assertEquals("anthropic/sonnet", chain.complete("p", 100).orElseThrow().generatedBy());
  }

  @Test
  void emptyReplyMovesOnWithoutCooldown() {
    AiFallbackChain chain = chain(level("groq", "llama", "g1,g2"));
    groq.fail("g1", "llama", AiResult.failure(AiFailure.INVALID_RESPONSE, "empty"));
    groq.answer("g2", "llama", "ok");
    chain.complete("p", 100);

    calls.clear();
    chain.complete("p", 100);
    assertEquals(List.of("groq:g1:llama", "groq:g2:llama"), calls);
  }

  @Test
  void everythingFailingReturnsEmpty() {
    AiFallbackChain chain = chain(level("anthropic", "sonnet", "c1"), level("groq", "llama", "g1"));
    claude.failAlways(AiResult.failure(AiFailure.TRANSIENT, "down"));
    groq.failAlways(AiResult.failure(AiFailure.RATE_LIMITED, "429"));

    assertFalse(chain.complete("p", 100).isPresent());
  }

  @Test
  void envChainWaitsOutAShortRateLimitAndRetries() {
    AiFallbackChain chain = chain(level("groq", "llama", "g1"));
    groq.failOnce(
        "g1", "llama", AiResult.failure(AiFailure.RATE_LIMITED, Duration.ofSeconds(3), ""));
    groq.answer("g1", "llama", "ok");

    assertEquals("ok", chain.complete("p", 100).orElseThrow().text());
    assertEquals(List.of("groq:g1:llama", "groq:g1:llama"), calls);
    assertEquals(List.of(Duration.ofSeconds(3)), slept);
  }

  @Test
  void envChainDoesNotWaitForALongCooldown() {
    AiFallbackChain chain = chain(level("groq", "llama", "g1"));
    groq.failOnce(
        "g1", "llama", AiResult.failure(AiFailure.RATE_LIMITED, Duration.ofSeconds(60), ""));
    groq.answer("g1", "llama", "ok");

    assertFalse(chain.complete("p", 100).isPresent());
    assertEquals(List.of("groq:g1:llama"), calls);
    assertTrue(slept.isEmpty());
  }

  @Test
  void envChainDoesNotWaitWhenASlotFailedWithoutCooldown() {
    AiFallbackChain chain = chain(level("groq", "llama", "g1"), level("gemini", "flash", "m1"));
    groq.failOnce(
        "g1", "llama", AiResult.failure(AiFailure.RATE_LIMITED, Duration.ofSeconds(3), ""));
    gemini.fail("m1", "flash", AiResult.failure(AiFailure.INVALID_RESPONSE, "empty"));

    assertFalse(chain.complete("p", 100).isPresent());
    assertTrue(slept.isEmpty(), "gemini can be tried now, so waiting for groq would not help");
  }

  @Test
  void dashboardProviderRetriesARateLimitAfterItsRetryAfter() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.replies.add(AiResult.failure(AiFailure.RATE_LIMITED, Duration.ofSeconds(7), "429"));
    dashboard.replies.add(AiResult.success("ok"));

    assertEquals("ok", dashboardChain(dashboard, 0).complete("p", 100).orElseThrow().text());
    assertEquals(2, dashboard.calls);
    assertEquals(List.of(Duration.ofSeconds(7)), slept);
  }

  @Test
  void dashboardProviderUsesTheDefaultWaitWithoutARetryAfter() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.replies.add(AiResult.failure(AiFailure.RATE_LIMITED, "429"));
    dashboard.replies.add(AiResult.success("ok"));

    dashboardChain(dashboard, 0).complete("p", 100);
    assertEquals(List.of(AiFallbackChain.DEFAULT_RETRY_WAIT), slept);
  }

  @Test
  void dashboardProviderGivesUpWhenAskedToWaitTooLong() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.replies.add(AiResult.failure(AiFailure.RATE_LIMITED, Duration.ofSeconds(60), "429"));

    AiProviderException e =
        assertThrows(
            AiProviderException.class, () -> dashboardChain(dashboard, 0).complete("p", 100));
    assertEquals(AiFailure.RATE_LIMITED, e.getFailure());
    assertEquals(1, dashboard.calls);
    assertTrue(slept.isEmpty());
  }

  @Test
  void dashboardProviderStopsAfterMaxAttempts() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.otherwise = AiResult.failure(AiFailure.RATE_LIMITED, Duration.ofSeconds(2), "429");

    assertThrows(AiProviderException.class, () -> dashboardChain(dashboard, 0).complete("p", 100));
    assertEquals(AiFallbackChain.MAX_ATTEMPTS, dashboard.calls);
  }

  @Test
  void dashboardProviderDoesNotRetryOtherFailures() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.otherwise = AiResult.keyFailure(AiFailure.AUTH_FAILED, "401");

    assertThrows(AiProviderException.class, () -> dashboardChain(dashboard, 0).complete("p", 100));
    assertEquals(1, dashboard.calls);
    assertTrue(slept.isEmpty());
  }

  @Test
  void spacesEveryCallToTheConfiguredRate() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.otherwise = AiResult.success("ok");
    AiFallbackChain chain = dashboardChain(dashboard, 60); // one call a second

    chain.complete("p", 100);
    chain.complete(new AiRequest("rules", "post", 100, 0.0));
    chain.complete("p", 100);

    assertEquals(3, dashboard.calls);
    assertEquals(List.of(Duration.ofSeconds(1), Duration.ofSeconds(1)), slept);
  }

  @Test
  void doesNotWaitWhenThereIsNoAiToCall() {
    AiFallbackChain chain = spacedEnvChain(60);

    chain.complete("p", 100);
    chain.complete("p", 100);
    chain.complete("p", 100);

    assertTrue(slept.isEmpty(), "no provider is configured, so nothing should wait for a turn");
  }

  @Test
  void refusesACallWhoseTurnIsTooFarAwayWithoutCallingTheAi() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.otherwise = AiResult.success("ok");
    AiFallbackChain chain = dashboardChain(dashboard, 1); // one call a minute

    chain.complete("p", 100);
    AiDeferredException e = assertThrows(AiDeferredException.class, () -> chain.complete("p", 100));

    assertTrue(e.isTemporary());
    assertEquals(1, dashboard.calls, "the deferred call never reached the provider");
    assertTrue(slept.isEmpty(), "and was not retried after a wait");
  }

  @Test
  void moderationCannotQueueFarEnoughAheadToTurnAQuizAway() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.otherwise = AiResult.success("ok");
    // One call every 5s, and nothing really sleeps, so the queue only grows.
    AiRequest moderation = new AiRequest("rules", "post", 100, 0.0, AiRequest.Priority.LOW);
    AiFallbackChain.Sleeper noTime = duration -> {};

    // A burst of posts: low-priority calls take turns at most 10s ahead, then are deferred.
    int accepted = 0;
    int deferred = 0;
    AiFallbackChain burst =
        new AiFallbackChain(
            new QuizAiProperties(),
            List.of(),
            dashboardResolver(),
            null,
            dashboard,
            clock,
            12,
            noTime);
    for (int i = 0; i < 10; i++) {
      try {
        burst.complete(moderation);
        accepted++;
      } catch (AiDeferredException e) {
        deferred++;
      }
    }
    assertEquals(3, accepted, "turns now, +5s and +10s");
    assertEquals(7, deferred);

    // A quiz call still gets a turn (15s away, within the 30s a normal call may wait).
    assertEquals("ok", burst.complete("quiz prompt", 100).orElseThrow().text());
  }

  @Test
  void spacesEachProviderCallOfTheEnvChain() {
    AiFallbackChain chain =
        spacedEnvChain(60, level("anthropic", "sonnet", "c1"), level("groq", "llama", "g1"));
    claude.failAlways(AiResult.failure(AiFailure.TRANSIENT, "down"));
    groq.answer("g1", "llama", "ok");

    assertEquals("ok", chain.complete("p", 100).orElseThrow().text());
    assertEquals(List.of(Duration.ofSeconds(1)), slept, "the second provider waited its turn");
  }

  @Test
  void anInterruptedWaitDefersTheCall() {
    FakeDashboard dashboard = new FakeDashboard();
    dashboard.otherwise = AiResult.success("ok");
    QuizAiProperties none = new QuizAiProperties();
    AiConfigResolver resolver = mock(AiConfigResolver.class);
    when(resolver.active())
        .thenReturn(
            Optional.of(
                new AiConfigResolver.ActiveAiConfig(
                    "claude", "https://api.example.com/v1", "m", "key-12345678")));
    AiFallbackChain chain =
        new AiFallbackChain(
            none,
            List.of(),
            resolver,
            null,
            dashboard,
            clock,
            60,
            duration -> {
              throw new InterruptedException();
            });

    chain.complete("p", 100); // first turn needs no wait
    try {
      assertThrows(AiDeferredException.class, () -> chain.complete("p", 100));
      assertEquals(1, dashboard.calls);
      assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is kept for the caller");
    } finally {
      Thread.interrupted(); // clear it for the next test
    }
  }

  @Test
  void levelsWithoutKeysOrModelsOrUnknownProvidersAreSkipped() {
    AiFallbackChain chain =
        chain(
            level("anthropic", "sonnet", " , "),
            level("groq", "", "g1"),
            level("openai", "gpt", "o1"),
            level("gemini", "flash", "m1"));
    gemini.answer("m1", "flash", "ok");

    assertEquals("gemini/flash", chain.complete("p", 100).orElseThrow().generatedBy());
    assertEquals(List.of("gemini:m1:flash"), calls);
  }

  private AiFallbackChain chain(QuizAiProperties.Level... levels) {
    QuizAiProperties properties = new QuizAiProperties();
    properties.setChain(List.of(levels));
    return new AiFallbackChain(properties, List.of(claude, groq, gemini), clock, sleeper);
  }

  /** An .env chain with request spacing at {@code requestsPerMinute}. */
  private AiFallbackChain spacedEnvChain(int requestsPerMinute, QuizAiProperties.Level... levels) {
    QuizAiProperties properties = new QuizAiProperties();
    properties.setChain(List.of(levels));
    return new AiFallbackChain(
        properties,
        List.of(claude, groq, gemini),
        null,
        null,
        null,
        clock,
        requestsPerMinute,
        sleeper);
  }

  private static AiConfigResolver dashboardResolver() {
    AiConfigResolver resolver = mock(AiConfigResolver.class);
    when(resolver.active())
        .thenReturn(
            Optional.of(
                new AiConfigResolver.ActiveAiConfig(
                    "claude", "https://api.example.com/v1", "m", "key-12345678")));
    return resolver;
  }

  /** A chain whose Ops Dashboard connection is {@code dashboard}. */
  private AiFallbackChain dashboardChain(FakeDashboard dashboard, int requestsPerMinute) {
    AiConfigResolver resolver = dashboardResolver();
    return new AiFallbackChain(
        new QuizAiProperties(),
        List.of(),
        resolver,
        null,
        dashboard,
        clock,
        requestsPerMinute,
        sleeper);
  }

  /**
   * The Ops Dashboard connection: answers with {@link #replies} in order, then {@link #otherwise}.
   */
  private static class FakeDashboard extends OpenAiCompatibleClient {
    final Deque<AiResult> replies = new ArrayDeque<>();
    AiResult otherwise = AiResult.failure(AiFailure.TRANSIENT, "not scripted");
    int calls;

    FakeDashboard() {
      super(RestClient.builder(), new ObjectMapper());
    }

    @Override
    public AiResult call(String endpoint, String model, String apiKey, AiRequest request) {
      calls++;
      return replies.isEmpty() ? otherwise : replies.poll();
    }
  }

  private static QuizAiProperties.Level level(String provider, String models, String keys) {
    QuizAiProperties.Level level = new QuizAiProperties.Level();
    level.setProvider(provider);
    level.setModels(List.of(models.split(",", -1)));
    level.setKeys(List.of(keys.split(",", -1)));
    return level;
  }

  /** Records every call; each key+model answers with its latest script, else the default. */
  private class FakeProvider implements AiProvider {
    private final String name;
    private final Map<String, AiResult> scripted = new HashMap<>();
    private final Map<String, Deque<AiResult>> once = new HashMap<>();
    private AiResult otherwise = AiResult.failure(AiFailure.TRANSIENT, "not scripted");

    FakeProvider(String name) {
      this.name = name;
    }

    void answer(String key, String model, String text) {
      scripted.put(key + ":" + model, AiResult.success(text));
    }

    void fail(String key, String model, AiResult result) {
      scripted.put(key + ":" + model, result);
    }

    /** {@code result} for the next call to this key+model only. */
    void failOnce(String key, String model, AiResult result) {
      once.computeIfAbsent(key + ":" + model, k -> new ArrayDeque<>()).add(result);
    }

    void failAlways(AiResult result) {
      otherwise = result;
    }

    @Override
    public String name() {
      return name;
    }

    @Override
    public AiResult call(String model, String apiKey, String prompt, int maxTokens) {
      calls.add(name + ":" + apiKey + ":" + model);
      Deque<AiResult> next = once.get(apiKey + ":" + model);
      if (next != null && !next.isEmpty()) {
        return next.poll();
      }
      return scripted.getOrDefault(apiKey + ":" + model, otherwise);
    }
  }

  private static class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant start) {
      this.now = start;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
