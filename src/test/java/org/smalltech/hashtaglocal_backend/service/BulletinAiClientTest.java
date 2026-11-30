package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiFallbackChain;
import org.smalltech.hashtaglocal_backend.service.ai.AiFallbackChain.AiCompletion;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.ai.AiRequest;
import org.smalltech.hashtaglocal_backend.service.weather.WeatherSnapshot;

class BulletinAiClientTest {

  private static final WeatherSnapshot WEATHER =
      WeatherSnapshot.builder().minTemp(21.0).maxTemp(29.0).rainProbability(47.0).build();
  private static final Optional<AiCompletion> REPLY =
      Optional.of(new AiCompletion("Skip the two-wheeler today.", "claude/model"));

  private final AiFallbackChain ai = mock(AiFallbackChain.class);

  private BulletinAiClient client() {
    return new BulletinAiClient(ai);
  }

  private BulletinAiClient.WeatherSummary summarize(BulletinAiClient client) {
    return client.generateWeatherSummary("Satara", WEATHER, List.of());
  }

  private static AiProviderException failure(AiFailure failure) {
    return new AiProviderException("failed", failure);
  }

  @Test
  void returnsTheAiSummaryFromTheAiProvider() {
    when(ai.complete(
            argThat((AiRequest r) -> r.prompt().contains("Satara") && r.temperature() == 0.7)))
        .thenReturn(REPLY);

    BulletinAiClient.WeatherSummary summary = summarize(client());

    assertEquals("Skip the two-wheeler today.", summary.text());
    assertFalse(summary.fallback());
  }

  @Test
  void fallsBackWhenTheAiFails() {
    when(ai.complete(any(AiRequest.class))).thenThrow(failure(AiFailure.RATE_LIMITED));

    BulletinAiClient.WeatherSummary summary = summarize(client());

    assertTrue(summary.fallback());
    assertEquals("Today: 21°C to 29°C, 47% chance of rain.", summary.text());
    // Retrying is AiFallbackChain's job, so the client calls it once.
    verify(ai, times(1)).complete(any(AiRequest.class));
  }

  @Test
  void fallsBackWhenTheAiHasNoReply() {
    when(ai.complete(any(AiRequest.class))).thenReturn(Optional.empty());

    assertTrue(summarize(client()).fallback());
  }

  @Test
  void quizExplanationIsEmptyWhenTheAiFails() {
    when(ai.complete(any(AiRequest.class))).thenThrow(failure(AiFailure.TRANSIENT));

    assertEquals("", client().generateQuizExplanation("Q?", "A"));
  }
}
