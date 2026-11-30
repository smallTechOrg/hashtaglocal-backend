package org.smalltech.hashtaglocal_backend.service.ai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends a prompt to the AI. Every AI feature goes through here: quiz generation and review, the
 * bulletin weather summary and quiz explanation ({@code BulletinAiClient}), and feed moderation
 * ({@code AiFeedModerationClient}).
 *
 * <p><b>Ops Dashboard connection.</b> When an admin has saved an AI connection ({@link
 * AiConfigResolver}), only that OpenAI-compatible endpoint/model/key is used, through {@link
 * OpenAiCompatibleClient}. It is read at request time, so a save takes effect on the next call
 * without a restart. A failure there is thrown as an {@link AiProviderException} instead of
 * silently falling back, so the admin sees what is wrong.
 *
 * <p><b>.env chain (deprecated fallback).</b> With no saved config, the prompt goes down the
 * configured providers until one answers. The Groq and Gemini levels are deprecated: save the
 * provider in the Ops Dashboard instead. Order: the best model on every key, then the next model,
 * then the next provider.
 *
 * <p>A slot that fails is put on cooldown, so later calls skip it without trying: seconds for a
 * rate limit, an hour for used-up quota, until restart for a bad key or missing model. A key-level
 * failure (bad key, no credit) skips every model on that key. Cooldowns live in memory and reset on
 * restart.
 *
 * <p>A BAD_REQUEST means the request itself was rejected, so the rest of that provider is skipped
 * for this call (without a cooldown) and the next provider is tried.
 *
 * <p><b>Rate limits.</b> Calls from every AI feature are spaced to {@code ai.requests-per-minute}
 * together, since they share the provider's per-minute limit. A call waits at most {@link
 * #MAX_QUEUE_WAIT} for its turn, else it is refused with {@link AiDeferredException} (try again
 * later); nothing waits when there is no provider call to make. A rate limit that still gets
 * through is retried (up to {@link #MAX_ATTEMPTS} calls) after the wait the provider asked for, for
 * both the Ops Dashboard connection and the .env chain (when every slot is briefly cooling down). A
 * wait over {@link #MAX_RETRY_WAIT} means a daily or token limit, so it is not retried.
 */
@Component
@Slf4j
public class AiFallbackChain {

  static final Duration DEFAULT_RATE_LIMIT_COOLDOWN = Duration.ofSeconds(30);
  static final Duration DEFAULT_QUOTA_COOLDOWN = Duration.ofHours(1);
  static final Duration TRANSIENT_COOLDOWN = Duration.ofMinutes(1);

  /** Calls per {@link #complete} when rate limited: the first try plus two retries. */
  static final int MAX_ATTEMPTS = 3;

  /** Wait before retrying a rate limit that came with no Retry-After. */
  static final Duration DEFAULT_RETRY_WAIT = Duration.ofSeconds(5);

  /** A longer wait than this means a daily or token limit, so retrying now will not help. */
  static final Duration MAX_RETRY_WAIT = Duration.ofSeconds(15);

  /**
   * The longest a call waits for its turn under {@code ai.requests-per-minute}. When the queue is
   * longer (e.g. a burst of feed posts), the call is refused with {@link AiDeferredException}
   * instead of holding its thread (and any DB connection) for minutes.
   */
  static final Duration MAX_QUEUE_WAIT = Duration.ofSeconds(30);

  /**
   * The longest a {@link AiRequest.Priority#LOW} call (feed moderation) waits for its turn. Kept
   * well under {@link #MAX_QUEUE_WAIT}, so moderation alone can never fill the queue far enough to
   * turn a quiz or bulletin call away.
   */
  static final Duration MAX_LOW_PRIORITY_QUEUE_WAIT = Duration.ofSeconds(10);

  /** Logged when there is no AI at all, so this is not mistaken for a provider outage. */
  public static final String NOT_CONFIGURED =
      "AI is not configured: no AI provider is saved in the Ops Dashboard (AI Provider page) and"
          + " no QUIZ_* keys are set. Feed posts will be FLAGGED for review, bulletin texts use"
          + " the fallback line and no quizzes are generated. Save a provider in the Ops"
          + " Dashboard. (GEMINI_API_KEY and GROQ_API_KEY are no longer read.)";

  /** The reply text and which provider/model wrote it, e.g. "groq/llama-x". */
  public record AiCompletion(String text, String generatedBy) {}

  /** One provider + model + key. Labels use the key's position, never the key itself. */
  record Slot(AiProvider provider, String model, String apiKey, int keyNumber) {
    String keyLabel() {
      return provider.name() + "#" + keyNumber;
    }

    String label() {
      return keyLabel() + "/" + model;
    }
  }

  /** Waits; a seam so tests do not really sleep. */
  @FunctionalInterface
  interface Sleeper {
    void sleep(Duration duration) throws InterruptedException;
  }

  private final List<Slot> slots;
  private final AiConfigResolver configResolver;
  private final EndpointValidator endpointValidator;
  private final OpenAiCompatibleClient client;
  private final Clock clock;
  private final Map<String, Instant> cooldownUntil = new ConcurrentHashMap<>();
  // Targets in cooldownUntil whose latest cooldown is for a rate limit (worth a short wait).
  private final Set<String> rateLimited = ConcurrentHashMap.newKeySet();
  private final long requestIntervalMillis;
  private final Sleeper sleeper;
  private long nextRequestAtMillis;

  @Autowired
  public AiFallbackChain(
      QuizAiProperties properties,
      List<AiProvider> providers,
      AiConfigResolver configResolver,
      EndpointValidator endpointValidator,
      OpenAiCompatibleClient client,
      @Value("${ai.requests-per-minute:12}") int requestsPerMinute) {
    this(
        properties,
        providers,
        configResolver,
        endpointValidator,
        client,
        Clock.systemUTC(),
        requestsPerMinute,
        duration -> Thread.sleep(duration.toMillis()));
  }

  /** No request spacing. */
  public AiFallbackChain(
      QuizAiProperties properties,
      List<AiProvider> providers,
      AiConfigResolver configResolver,
      EndpointValidator endpointValidator,
      OpenAiCompatibleClient client) {
    this(properties, providers, configResolver, endpointValidator, client, 0);
  }

  /** The .env chain only, with no Ops Dashboard connection and no request spacing. */
  public AiFallbackChain(QuizAiProperties properties, List<AiProvider> providers) {
    this(properties, providers, null, null, null, 0);
  }

  /** The .env chain only, on {@code clock}; waits only advance {@code sleeper}. */
  AiFallbackChain(
      QuizAiProperties properties, List<AiProvider> providers, Clock clock, Sleeper sleeper) {
    this(properties, providers, null, null, null, clock, 0, sleeper);
  }

  AiFallbackChain(
      QuizAiProperties properties,
      List<AiProvider> providers,
      AiConfigResolver configResolver,
      EndpointValidator endpointValidator,
      OpenAiCompatibleClient client,
      Clock clock,
      int requestsPerMinute,
      Sleeper sleeper) {
    this.clock = clock;
    this.configResolver = configResolver;
    this.endpointValidator = endpointValidator;
    this.client = client;
    this.requestIntervalMillis = requestsPerMinute > 0 ? 60_000L / requestsPerMinute : 0;
    this.sleeper = sleeper;
    this.slots = buildSlots(properties, providers);
    log.info(
        "AI chain: {}",
        slots.isEmpty()
            ? "no providers configured"
            : slots.stream().map(Slot::label).collect(Collectors.joining(" -> ")));
  }

  /**
   * The reply from the Ops Dashboard connection, or else the first successful reply from the .env
   * chain. Empty when the reply had no usable text, or (.env chain) every slot failed or is cooling
   * down.
   *
   * @throws AiProviderException when the Ops Dashboard connection fails
   */
  public Optional<AiCompletion> complete(String prompt, int maxTokens) {
    return complete(AiRequest.of(prompt, maxTokens));
  }

  /**
   * Like {@link #complete(String, int)}, with a system prompt and temperature.
   *
   * @throws AiDeferredException when the AI was not called because the shared request queue is too
   *     long (or the wait was interrupted); try again later
   * @throws AiProviderException when the Ops Dashboard connection fails
   */
  public Optional<AiCompletion> complete(AiRequest request) {
    for (int attempt = 1; ; attempt++) {
      Optional<AiConfigResolver.ActiveAiConfig> configured =
          configResolver == null ? Optional.empty() : configResolver.active();
      if (configured.isPresent()) {
        // Outside the try: a deferral is not a provider rate limit, so it is not retried here.
        awaitRequestSlot(request);
        try {
          return completeWithConfig(configured.get(), request);
        } catch (AiProviderException e) {
          Duration wait = retryWait(e);
          if (wait == null || attempt >= MAX_ATTEMPTS) {
            throw e;
          }
          logRetry(attempt, wait);
          if (!pause(wait)) {
            throw e;
          }
        }
      } else {
        Optional<AiCompletion> reply = completeWithEnvChain(request);
        Duration wait = reply.isPresent() ? null : soonestRetry();
        if (wait == null || attempt >= MAX_ATTEMPTS) {
          return reply;
        }
        logRetry(attempt, wait);
        if (!pause(wait)) {
          return reply;
        }
      }
    }
  }

  /**
   * How long to wait before retrying a failed Ops Dashboard call, or null to give up: only a rate
   * limit is retried, after the provider's Retry-After (or {@link #DEFAULT_RETRY_WAIT}), and not
   * when it asks for more than {@link #MAX_RETRY_WAIT} (a daily or token limit).
   */
  private static Duration retryWait(AiProviderException e) {
    if (e.getFailure() != AiFailure.RATE_LIMITED) {
      return null;
    }
    Duration asked = e.getRetryAfter();
    if (asked == null || asked.isZero() || asked.isNegative()) {
      return DEFAULT_RETRY_WAIT;
    }
    if (asked.compareTo(MAX_RETRY_WAIT) > 0) {
      log.warn("AI rate limited; provider asks to wait {}s, too long to retry", asked.toSeconds());
      return null;
    }
    return asked;
  }

  /**
   * After the .env chain gave nothing: how long until a slot comes off cooldown, when every slot is
   * cooling down for a rate limit and the first one is back within {@link #MAX_RETRY_WAIT}. Null
   * otherwise (a slot was tried and failed without cooldown, is out for another reason such as used
   * up quota, or nothing is back soon), since waiting would not help.
   */
  private Duration soonestRetry() {
    Instant now = clock.instant();
    Instant soonest = null;
    for (Slot slot : slots) {
      Instant slotUntil = activeCooldown(now, slot.label());
      Instant keyUntil = activeCooldown(now, slot.keyLabel());
      if (slotUntil == null && keyUntil == null) {
        return null;
      }
      if ((slotUntil != null && !rateLimited.contains(slot.label()))
          || (keyUntil != null && !rateLimited.contains(slot.keyLabel()))) {
        return null;
      }
      Instant until = later(slotUntil, keyUntil);
      if (soonest == null || until.isBefore(soonest)) {
        soonest = until;
      }
    }
    if (soonest == null) {
      return null;
    }
    Duration wait = Duration.between(now, soonest);
    return wait.compareTo(MAX_RETRY_WAIT) <= 0 ? wait : null;
  }

  /** When {@code target}'s cooldown ends, or null when it is not cooling down. */
  private Instant activeCooldown(Instant now, String target) {
    Instant until = cooldownUntil.get(target);
    return until != null && now.isBefore(until) ? until : null;
  }

  private static Instant later(Instant a, Instant b) {
    if (a == null) {
      return b;
    }
    return b == null || a.isAfter(b) ? a : b;
  }

  private static void logRetry(int attempt, Duration wait) {
    log.warn(
        "AI rate limited (attempt {}/{}); retrying in {} ms",
        attempt,
        MAX_ATTEMPTS,
        wait.toMillis());
  }

  /** Sleeps; false (with the interrupt flag set again) when interrupted. */
  private boolean pause(Duration wait) {
    try {
      sleeper.sleep(wait);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      log.warn("AI wait interrupted");
      return false;
    }
  }

  /**
   * Waits for this request's turn under {@code ai.requests-per-minute}, shared by every AI caller
   * (bulletin, moderation, quizzes) since they all use the same provider and its per-minute limit.
   * Called right before each provider call, so nothing waits when no call will be made. The slot is
   * reserved under the lock; the sleep is outside it.
   *
   * <p>A {@link AiRequest.Priority#LOW} request (feed moderation) only takes a turn at most {@link
   * #MAX_LOW_PRIORITY_QUEUE_WAIT} away, so it can never push the queue further out than that: a
   * quiz or bulletin call arriving during a burst of posts still gets a turn within about that
   * long.
   *
   * @throws AiDeferredException when the turn is further away than the request's priority allows
   *     (nothing is reserved), or the wait is interrupted
   */
  private void awaitRequestSlot(AiRequest request) {
    Duration maxWait =
        request.priority() == AiRequest.Priority.LOW ? MAX_LOW_PRIORITY_QUEUE_WAIT : MAX_QUEUE_WAIT;
    long delayMillis = reserveRequestSlot(maxWait);
    if (delayMillis < 0) {
      log.warn(
          "AI request queue is over {}s long for a {} priority call; call deferred",
          maxWait.toSeconds(),
          request.priority());
      throw new AiDeferredException(
          "AI is busy: the request queue is over "
              + maxWait.toSeconds()
              + "s long. Try again"
              + " shortly.");
    }
    if (delayMillis > 0 && !pause(Duration.ofMillis(delayMillis))) {
      throw new AiDeferredException("AI call interrupted while waiting for its turn");
    }
  }

  /** Milliseconds until this request's turn, or -1 (nothing reserved) when over {@code maxWait}. */
  private synchronized long reserveRequestSlot(Duration maxWait) {
    if (requestIntervalMillis <= 0) {
      return 0;
    }
    long now = clock.millis();
    long slot = Math.max(now, nextRequestAtMillis);
    long delay = slot - now;
    if (delay > maxWait.toMillis()) {
      return -1;
    }
    nextRequestAtMillis = slot + requestIntervalMillis;
    return delay;
  }

  /** The .env chain's provider/model pairs in order, for display. Never includes keys. */
  public List<String> envChainSummary() {
    return slots.stream().map(s -> s.provider().name() + "/" + s.model()).distinct().toList();
  }

  /** Whether the deprecated .env chain has at least one usable provider/model/key. */
  public boolean hasEnvChain() {
    return !slots.isEmpty();
  }

  /**
   * One call to {@code config} with no fallback and no cooldown. An empty reply is returned as
   * empty (the caller may retry); every other failure is thrown with a sanitized reason.
   */
  private Optional<AiCompletion> completeWithConfig(
      AiConfigResolver.ActiveAiConfig config, AiRequest request) {
    AiResult result = callConfigured(config, request);
    String label = config.label();
    if (result.isSuccess()) {
      log.info("AI reply from {} (Ops Dashboard config)", label);
      return Optional.of(new AiCompletion(result.text(), label));
    }
    String detail = SecretRedactor.redact(result.detail(), config.apiKey());
    log.warn("AI {} (Ops Dashboard config) failed: {} ({})", label, result.failure(), detail);
    if (result.failure() == AiFailure.INVALID_RESPONSE) {
      return Optional.empty();
    }
    throw new AiProviderException(
        describe(result.failure()) + " [" + label + "]: " + detail,
        result.failure(),
        result.retryAfter());
  }

  /**
   * Calls {@code config} after checking the endpoint is allowed. Shared with the Ops Dashboard's
   * "Test". Never throws; a blocked endpoint is a BAD_REQUEST.
   */
  public AiResult callConfigured(
      AiConfigResolver.ActiveAiConfig config, String prompt, int maxTokens) {
    return callConfigured(config, AiRequest.of(prompt, maxTokens));
  }

  private AiResult callConfigured(AiConfigResolver.ActiveAiConfig config, AiRequest request) {
    if (client == null) {
      return AiResult.failure(AiFailure.BAD_REQUEST, "no Ops Dashboard connection client");
    }
    if (endpointValidator != null) {
      try {
        endpointValidator.validate(config.endpoint());
      } catch (IllegalArgumentException e) {
        return AiResult.failure(AiFailure.BAD_REQUEST, e.getMessage());
      }
    }
    return client.call(config.endpoint(), config.model(), config.apiKey(), request);
  }

  /** A short, admin-facing description of a failure type. */
  public static String describe(AiFailure failure) {
    return switch (failure) {
      case RATE_LIMITED -> "AI provider rate limit reached, try again shortly";
      case QUOTA_EXHAUSTED -> "AI provider quota or credit used up";
      case AUTH_FAILED -> "AI provider rejected the API key";
      case MODEL_UNAVAILABLE -> "AI model not found or not available for this key";
      case TRANSIENT -> "AI provider unreachable or failing";
      case INVALID_RESPONSE -> "AI provider reply had no usable text";
      case BAD_REQUEST -> "AI provider rejected the request";
    };
  }

  private Optional<AiCompletion> completeWithEnvChain(AiRequest request) {
    if (slots.isEmpty()) {
      log.error(NOT_CONFIGURED);
      return Optional.empty();
    }
    Set<String> skippedProviders = new HashSet<>();
    for (Slot slot : slots) {
      if (skippedProviders.contains(slot.provider().name()) || isCoolingDown(slot)) {
        continue;
      }
      awaitRequestSlot(request); // per provider call, so trying several slots is spaced too
      AiResult result = slot.provider().call(slot.model(), slot.apiKey(), request);
      if (result.isSuccess()) {
        log.info("AI reply from {}", slot.label());
        return Optional.of(
            new AiCompletion(result.text(), slot.provider().name() + "/" + slot.model()));
      }
      log.warn("AI {} failed: {} ({})", slot.label(), result.failure(), result.detail());
      if (result.failure() == AiFailure.BAD_REQUEST) {
        skippedProviders.add(slot.provider().name());
      } else {
        coolDown(slot, result);
      }
    }
    log.warn("AI: every provider failed or is cooling down");
    return Optional.empty();
  }

  private boolean isCoolingDown(Slot slot) {
    Instant now = clock.instant();
    return isBefore(now, cooldownUntil.get(slot.label()))
        || isBefore(now, cooldownUntil.get(slot.keyLabel()));
  }

  private static boolean isBefore(Instant now, Instant until) {
    return until != null && now.isBefore(until);
  }

  private void coolDown(Slot slot, AiResult result) {
    Instant until = cooldownEnd(result);
    if (until == null) {
      return;
    }
    String target = result.wholeKey() ? slot.keyLabel() : slot.label();
    cooldownUntil.put(target, until);
    if (result.failure() == AiFailure.RATE_LIMITED) {
      rateLimited.add(target);
    } else {
      rateLimited.remove(target);
    }
    log.warn(
        "AI {} cooling down {}",
        target,
        until.equals(Instant.MAX) ? "until restart" : "until " + until);
  }

  /** When the slot may be tried again; null for no cooldown. */
  private Instant cooldownEnd(AiResult result) {
    Instant now = clock.instant();
    return switch (result.failure()) {
      case RATE_LIMITED -> now.plus(orDefault(result.retryAfter(), DEFAULT_RATE_LIMIT_COOLDOWN));
      case QUOTA_EXHAUSTED -> now.plus(orDefault(result.retryAfter(), DEFAULT_QUOTA_COOLDOWN));
      case TRANSIENT -> now.plus(TRANSIENT_COOLDOWN);
      case AUTH_FAILED, MODEL_UNAVAILABLE -> Instant.MAX;
      case INVALID_RESPONSE, BAD_REQUEST -> null;
    };
  }

  private static Duration orDefault(Duration value, Duration fallback) {
    return value != null && !value.isZero() && !value.isNegative() ? value : fallback;
  }

  /** Providers in the .env chain that are deprecated in favour of the Ops Dashboard config. */
  static final Set<String> DEPRECATED_PROVIDERS = Set.of("groq", "gemini");

  /** Slots in order: for each level, each model across all keys. Unusable levels are skipped. */
  private static List<Slot> buildSlots(QuizAiProperties properties, List<AiProvider> providers) {
    Map<String, AiProvider> byName =
        providers.stream().collect(Collectors.toMap(AiProvider::name, Function.identity()));
    List<Slot> result = new ArrayList<>();
    for (QuizAiProperties.Level level : properties.getChain()) {
      AiProvider provider = byName.get(level.getProvider());
      if (provider == null) {
        log.error("AI chain: unknown provider '{}', skipped", level.getProvider());
        continue;
      }
      List<String> models = clean(level.getModels());
      List<String> keys = clean(level.getKeys());
      if (models.isEmpty() || keys.isEmpty()) {
        log.info("AI chain: {} has no models or no keys, skipped", provider.name());
        continue;
      }
      if (DEPRECATED_PROVIDERS.contains(provider.name())) {
        log.warn(
            "AI chain: the .env {} fallback is deprecated and will be removed. Save the AI"
                + " provider in the Ops Dashboard instead.",
            provider.name());
      }
      for (String model : models) {
        for (int i = 0; i < keys.size(); i++) {
          result.add(new Slot(provider, model, keys.get(i), i + 1));
        }
      }
    }
    return List.copyOf(result);
  }

  private static List<String> clean(List<String> values) {
    return values == null
        ? List.of()
        : values.stream().map(String::trim).filter(v -> !v.isEmpty()).distinct().toList();
  }
}
