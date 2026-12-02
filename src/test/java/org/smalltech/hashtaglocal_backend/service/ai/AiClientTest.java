package org.smalltech.hashtaglocal_backend.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AiClientTest {

  private static final String KEY = "r0-test-key-123456";
  private static final String URL = "https://api.router0.smalltech.in/v1";

  private final OpenAiCompatibleClient http = mock(OpenAiCompatibleClient.class);

  private AiClient client(String key) {
    Router0Properties properties = new Router0Properties();
    properties.setApiKey(key);
    return new AiClient(properties, http);
  }

  @Test
  void withNoKeyAiIsOffAndNothingIsCalled() {
    AiClient ai = client("");

    assertFalse(ai.isConfigured());
    AiProviderException e = assertThrows(AiProviderException.class, () -> ai.complete("hi", 10));
    assertEquals(AiFailure.NOT_CONFIGURED, e.getFailure());
    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
    assertEquals("AI_UNAVAILABLE", e.getType());
    assertFalse(e.isTemporary());
    assertEquals(AiFailure.NOT_CONFIGURED, ai.test("hi", 10).failure());
    verifyNoInteractions(http);
  }

  @Test
  void callsRouter0WithTheDefaultModel() {
    when(http.call(eq(URL), eq("claude-sonnet-5-5"), eq(KEY), any(AiRequest.class)))
        .thenReturn(AiResult.success("OK"));

    Optional<AiClient.AiCompletion> reply = client(KEY).complete("hi", 10);

    assertTrue(reply.isPresent());
    assertEquals("OK", reply.get().text());
    assertEquals("router0/claude-sonnet-5-5", reply.get().generatedBy());
  }

  @Test
  void aReplyWithNoTextIsEmpty() {
    when(http.call(any(), any(), any(), any(AiRequest.class)))
        .thenReturn(AiResult.failure(AiFailure.INVALID_RESPONSE, "reply had no text"));

    assertTrue(client(KEY).complete("hi", 10).isEmpty());
  }

  @Test
  void aFailureIsThrownWithTheKeyMasked() {
    when(http.call(any(), any(), any(), any(AiRequest.class)))
        .thenReturn(AiResult.keyFailure(AiFailure.AUTH_FAILED, "401 bad key " + KEY));

    AiProviderException e =
        assertThrows(AiProviderException.class, () -> client(KEY).complete("hi", 10));

    assertEquals(AiFailure.AUTH_FAILED, e.getFailure());
    assertEquals(HttpStatus.BAD_GATEWAY, e.getStatus());
    assertFalse(e.getMessage().contains(KEY));
    assertFalse(client(KEY).test("hi", 10).detail().contains(KEY));
  }

  @Test
  void usesTheModelSetInTheOpsDashboardAtCallTime() {
    AiModelSettings settings = org.mockito.Mockito.mock(AiModelSettings.class);
    when(settings.model()).thenReturn("first-model", "second-model");
    Router0Properties properties = new Router0Properties();
    properties.setApiKey(KEY);
    AiClient ai = new AiClient(properties, http, settings);
    when(http.call(eq(URL), any(), eq(KEY), any(AiRequest.class)))
        .thenReturn(AiResult.success("OK"));

    assertEquals("router0/first-model", ai.complete("hi", 10).get().generatedBy());
    assertEquals("router0/second-model", ai.complete("hi", 10).get().generatedBy());
  }

  @Test
  void testCanTryAnotherModelWithoutChangingTheCurrentOne() {
    when(http.call(eq(URL), eq("other-model"), eq(KEY), any(AiRequest.class)))
        .thenReturn(AiResult.success("OK"));
    AiClient ai = client(KEY);

    assertTrue(ai.test("other-model", "hi", 10).isSuccess());
    assertEquals("claude-sonnet-5-5", ai.model());
  }
}
