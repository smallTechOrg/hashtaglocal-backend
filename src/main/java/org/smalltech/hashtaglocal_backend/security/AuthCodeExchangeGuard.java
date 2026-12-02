package org.smalltech.hashtaglocal_backend.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Makes the Google sign-in callback idempotent.
 *
 * <p>A Google authorization code can be exchanged only once: a second exchange fails with
 * invalid_grant. When a client sends the same code twice (a double-mounted page, a retry, a
 * reload), the repeat gets the session created by the first exchange instead of an error, and a
 * repeat that arrives while the first is still running waits for it.
 *
 * <p>A repeat is honoured only for a short time, and only with the same redirect URI and device id
 * as the first request. Entries are keyed by a SHA-256 hash; the code itself is never stored or
 * logged. The cache is per instance, which covers a client repeating a request within a second.
 */
@Slf4j
@Component
public class AuthCodeExchangeGuard {

  static final Duration TTL = Duration.ofMinutes(2);

  private record Exchange(CompletableFuture<AuthTokenResponseData> result, Instant expiresAt) {}

  private final Map<String, Exchange> exchanges = new ConcurrentHashMap<>();
  private final Clock clock;

  @Autowired
  public AuthCodeExchangeGuard() {
    this(Clock.systemUTC());
  }

  AuthCodeExchangeGuard(Clock clock) {
    this.clock = clock;
  }

  /** Runs {@code exchange} for this code once; repeats within {@link #TTL} share its result. */
  public AuthTokenResponseData exchangeOnce(
      String code, String redirectUri, String deviceId, Supplier<AuthTokenResponseData> exchange) {
    Instant now = clock.instant();
    exchanges.values().removeIf(e -> !e.expiresAt().isAfter(now));

    String key = key(code, redirectUri, deviceId);
    Exchange mine = new Exchange(new CompletableFuture<>(), now.plus(TTL));
    Exchange existing = exchanges.putIfAbsent(key, mine);
    if (existing != null) {
      log.info("Repeated Google sign-in code: returning the result of the first exchange");
      return await(existing.result());
    }

    try {
      AuthTokenResponseData result = exchange.get();
      mine.result().complete(result);
      return result;
    } catch (RuntimeException e) {
      // A failed exchange is not remembered: waiting repeats get the same error, later ones retry.
      exchanges.remove(key, mine);
      mine.result().completeExceptionally(e);
      throw e;
    }
  }

  int size() {
    return exchanges.size();
  }

  private static AuthTokenResponseData await(CompletableFuture<AuthTokenResponseData> result) {
    try {
      return result.join();
    } catch (CompletionException e) {
      if (e.getCause() instanceof RuntimeException re) {
        throw re;
      }
      throw e;
    }
  }

  private static String key(String code, String redirectUri, String deviceId) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (String part : new String[] {code, redirectUri, deviceId}) {
        digest.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }
}
