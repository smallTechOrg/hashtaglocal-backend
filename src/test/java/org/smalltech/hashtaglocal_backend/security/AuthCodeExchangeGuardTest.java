package org.smalltech.hashtaglocal_backend.security;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.model.TokenResponse;
import org.smalltech.hashtaglocal_backend.model.response.AuthTokenResponseData;

class AuthCodeExchangeGuardTest {

  private static final class MutableClock extends Clock {
    Instant now = Instant.parse("2026-12-02T10:00:00Z");

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private final MutableClock clock = new MutableClock();
  private final AuthCodeExchangeGuard guard = new AuthCodeExchangeGuard(clock);
  private final AtomicInteger exchanges = new AtomicInteger();

  private AuthTokenResponseData session() {
    int n = exchanges.incrementAndGet();
    return AuthTokenResponseData.builder()
        .accessToken(TokenResponse.builder().value("access-" + n).expiry(1L).build())
        .build();
  }

  @Test
  void repeatedCodeReturnsTheFirstSessionWithoutASecondExchange() {
    AuthTokenResponseData first = guard.exchangeOnce("code", "https://x/cb", "dev", this::session);
    AuthTokenResponseData second = guard.exchangeOnce("code", "https://x/cb", "dev", this::session);

    assertEquals(1, exchanges.get());
    assertSame(first, second);
  }

  @Test
  void repeatWithADifferentDeviceOrRedirectIsExchangedAgain() {
    guard.exchangeOnce("code", "https://x/cb", "dev", this::session);
    guard.exchangeOnce("code", "https://x/cb", "other-dev", this::session);
    guard.exchangeOnce("code", "https://y/cb", "dev", this::session);

    assertEquals(3, exchanges.get());
  }

  @Test
  void failedExchangeIsNotRemembered() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            guard.exchangeOnce(
                "code",
                null,
                null,
                () -> {
                  throw new IllegalArgumentException("invalid_grant");
                }));

    assertEquals(0, guard.size());
    guard.exchangeOnce("code", null, null, this::session);
    assertEquals(1, exchanges.get());
  }

  @Test
  void repeatAfterTheWindowIsExchangedAgain() {
    guard.exchangeOnce("code", null, "dev", this::session);
    clock.now = clock.now.plus(AuthCodeExchangeGuard.TTL).plus(Duration.ofSeconds(1));
    guard.exchangeOnce("code", null, "dev", this::session);

    assertEquals(2, exchanges.get());
    assertEquals(1, guard.size());
  }

  @Test
  void concurrentRepeatsShareOneExchange() throws Exception {
    CountDownLatch inExchange = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<AuthTokenResponseData> a =
          pool.submit(
              () ->
                  guard.exchangeOnce(
                      "code",
                      null,
                      "dev",
                      () -> {
                        inExchange.countDown();
                        try {
                          release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                          throw new IllegalStateException(e);
                        }
                        return session();
                      }));
      assertTrue(inExchange.await(5, TimeUnit.SECONDS));
      Future<AuthTokenResponseData> b =
          pool.submit(() -> guard.exchangeOnce("code", null, "dev", this::session));
      release.countDown();

      assertSame(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
      assertEquals(1, exchanges.get());
    } finally {
      pool.shutdownNow();
    }
  }
}
