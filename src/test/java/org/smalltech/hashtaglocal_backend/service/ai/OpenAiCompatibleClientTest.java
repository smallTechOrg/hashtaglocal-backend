package org.smalltech.hashtaglocal_backend.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

class OpenAiCompatibleClientTest {

  private static final String REPLY =
      "{\"choices\":[{\"message\":{\"content\":\"{\\\"question\\\": \\\"Q\\\"}\"}}]}";

  /** Records each request instead of sending it. */
  private static class FakeServer extends OpenAiCompatibleClient {
    final List<String> urls = new ArrayList<>();
    final List<Map<String, Object>> bodies = new ArrayList<>();
    boolean rejectMaxTokens;
    boolean rejectTemperature;

    FakeServer() {
      super(RestClient.builder(), new ObjectMapper());
    }

    @Override
    protected String send(String url, String apiKey, Map<String, Object> body) {
      urls.add(url);
      bodies.add(body);
      if (rejectTemperature && body.containsKey("temperature")) {
        throw HttpClientErrorException.create(
            HttpStatus.BAD_REQUEST,
            "Bad Request",
            new HttpHeaders(),
            ("{\"error\":{\"message\":\"Unsupported value: 'temperature' does not support 0 with"
                    + " this model. Only the default (1) value is supported.\"}}")
                .getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8);
      }
      if (rejectMaxTokens && body.containsKey("max_tokens")) {
        throw HttpClientErrorException.create(
            HttpStatus.BAD_REQUEST,
            "Bad Request",
            new HttpHeaders(),
            ("{\"error\":{\"message\":\"Unsupported parameter: 'max_tokens'. Use"
                    + " 'max_completion_tokens' instead.\"}}")
                .getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8);
      }
      return REPLY;
    }
  }

  private final OpenAiCompatibleClient client =
      new OpenAiCompatibleClient(RestClient.builder(), new ObjectMapper());

  @Test
  void baseUrlGetsTheChatPathAndFullUrlIsKept() {
    assertEquals(
        "https://api.router0.smalltech.in/v1/chat/completions",
        OpenAiCompatibleClient.chatUrl("https://api.router0.smalltech.in/v1"));
    assertEquals(
        "https://api.router0.smalltech.in/v1/chat/completions",
        OpenAiCompatibleClient.chatUrl("https://api.router0.smalltech.in/v1/"));
    assertEquals(
        "https://api.router0.smalltech.in/v1/chat/completions",
        OpenAiCompatibleClient.chatUrl(" https://api.router0.smalltech.in/v1/chat/completions "));
  }

  @Test
  void sendsMaxTokensByDefault() {
    FakeServer server = new FakeServer();

    AiResult result = server.call("https://api.example.com/v1", "m", "key-12345678", "hi", 700);

    assertTrue(result.isSuccess());
    assertEquals("{\"question\": \"Q\"}", result.text());
    assertEquals(List.of("https://api.example.com/v1/chat/completions"), server.urls);
    assertEquals(700, server.bodies.get(0).get("max_tokens"));
    assertFalse(server.bodies.get(0).containsKey("temperature"));
  }

  @Test
  void aReplyCutOffInsideItsThinkingHasNoTextAndSaysWhy() throws Exception {
    String cutOff =
        "{\"choices\":[{\"message\":{\"content\":\"<think>Let me consider\"},"
            + "\"finish_reason\":\"length\"}]}";

    assertEquals("", client.extractText(cutOff));
    assertEquals("length", client.finishReason(cutOff));
    assertEquals("unknown", client.finishReason(REPLY));
  }

  @Test
  void retriesWithMaxCompletionTokensWhenTheServerAsksForIt() {
    FakeServer server = new FakeServer();
    server.rejectMaxTokens = true; // some models reject it

    AiResult result =
        server.call("https://api.router0.smalltech.in/v1", "claude-x", "key-12345678", "hi", 700);

    assertTrue(result.isSuccess());
    assertEquals(2, server.bodies.size());
    assertEquals(700, server.bodies.get(1).get("max_completion_tokens"));
    assertFalse(server.bodies.get(1).containsKey("max_tokens"));
  }

  @Test
  void sendsTheSystemPromptAsASystemMessageAndTheTemperature() {
    FakeServer server = new FakeServer();

    AiResult result =
        server.call(
            "https://api.example.com/v1",
            "m",
            "key-12345678",
            new AiRequest("rules", "post", 300, 0.0));

    assertTrue(result.isSuccess());
    assertEquals(
        List.of(
            Map.of("role", "system", "content", "rules"),
            Map.of("role", "user", "content", "post")),
        server.bodies.get(0).get("messages"));
    assertEquals(0.0, server.bodies.get(0).get("temperature"));
  }

  @Test
  void sendsImagesAsImageUrlPartsAfterTheText() {
    FakeServer server = new FakeServer();

    AiResult result =
        server.call(
            "https://api.example.com/v1",
            "m",
            "key-12345678",
            new AiRequest(
                "rules", "issue", 300, 0.0, List.of("https://img/a.jpg", "https://img/b.jpg")));

    assertTrue(result.isSuccess());
    assertEquals(
        List.of(
            Map.of("role", "system", "content", "rules"),
            Map.of(
                "role",
                "user",
                "content",
                List.of(
                    Map.of("type", "text", "text", "issue"),
                    Map.of("type", "image_url", "image_url", Map.of("url", "https://img/a.jpg")),
                    Map.of("type", "image_url", "image_url", Map.of("url", "https://img/b.jpg"))))),
        server.bodies.get(0).get("messages"));
  }

  @Test
  void retriesWithoutTemperatureWhenTheModelRejectsIt() {
    FakeServer server = new FakeServer();
    server.rejectTemperature = true; // some models reject it

    AiResult result =
        server.call(
            "https://api.router0.smalltech.in/v1",
            "claude-x",
            "key-12345678",
            new AiRequest("rules", "post", 300, 0.0));

    assertTrue(result.isSuccess());
    assertEquals(2, server.bodies.size());
    assertFalse(server.bodies.get(1).containsKey("temperature"));
  }

  @Test
  void stripsThinkingBeforeTheAnswer() throws Exception {
    String raw =
        "{\"choices\":[{\"message\":{\"content\":\"<think>maybe {\\\"a\\\": 1}?</think>"
            + "{\\\"question\\\": \\\"Q\\\"}\"}}]}";

    assertEquals("{\"question\": \"Q\"}", client.extractText(raw));
  }

  @Test
  void refusesToCallWithoutAnEndpoint() {
    AiResult result = client.call("", "model", "key-12345678", "prompt", 10);

    assertEquals(AiFailure.BAD_REQUEST, result.failure());
  }

  @Test
  void classifiesCommonErrors() {
    HttpHeaders none = new HttpHeaders();
    assertEquals(AiFailure.AUTH_FAILED, client.classify(401, none, "{}").failure());
    assertTrue(client.classify(401, none, "{}").wholeKey());
    assertEquals(AiFailure.QUOTA_EXHAUSTED, client.classify(402, none, "{}").failure());
    assertEquals(
        AiFailure.QUOTA_EXHAUSTED,
        client
            .classify(400, none, "{\"error\":{\"message\":\"Your credit balance is too low\"}}")
            .failure());
    assertEquals(AiFailure.RATE_LIMITED, client.classify(429, none, "{}").failure());
    assertEquals(AiFailure.MODEL_UNAVAILABLE, client.classify(404, none, "{}").failure());
    assertEquals(
        AiFailure.MODEL_UNAVAILABLE,
        client
            .classify(400, none, "{\"error\":{\"message\":\"The model `x` does not exist\"}}")
            .failure());
    assertEquals(AiFailure.BAD_REQUEST, client.classify(400, none, "{}").failure());
    assertEquals(AiFailure.TRANSIENT, client.classify(503, none, "{}").failure());
  }

  @Test
  void masksKeysEchoedInErrors() {
    AiResult result =
        client.classify(
            401,
            new HttpHeaders(),
            "{\"error\":{\"message\":\"Incorrect API key provided: sk-proj-abc*****wxyz\"}}");

    assertFalse(result.detail().contains("sk-proj"), result.detail());
  }

  @Test
  void router0ModelErrorsAreModelFailuresWithTheirCodeShown() {
    HttpHeaders none = new HttpHeaders();
    AiResult notAllowed =
        client.classify(
            403,
            none,
            "{\"error\":{\"message\":\"model x is not allowed for this token\","
                + "\"type\":\"invalid_request_error\",\"code\":\"model_not_allowed\"}}");
    assertEquals(AiFailure.MODEL_UNAVAILABLE, notAllowed.failure());
    assertFalse(notAllowed.wholeKey());
    assertEquals(
        "403 model_not_allowed: model x is not allowed for this token", notAllowed.detail());

    AiResult notFound =
        client.classify(
            404,
            none,
            "{\"error\":{\"message\":\"unknown model bogus\",\"code\":\"model_not_found\"}}");
    assertEquals(AiFailure.MODEL_UNAVAILABLE, notFound.failure());
    assertEquals("404 model_not_found: unknown model bogus", notFound.detail());

    // A plain 403 is still the key's fault.
    assertEquals(AiFailure.AUTH_FAILED, client.classify(403, none, "{}").failure());
  }

  @Test
  void listsModelIdsFromTheModelsEndpoint() {
    List<String> urls = new ArrayList<>();
    OpenAiCompatibleClient models =
        new OpenAiCompatibleClient(RestClient.builder(), new ObjectMapper()) {
          @Override
          protected String get(String url, String apiKey) {
            urls.add(url);
            return "{\"object\":\"list\",\"data\":[{\"id\":\"b-model\"},{\"id\":\"a-model\"},"
                + "{\"id\":\"a-model\"},{\"id\":\"\"}]}";
          }
        };

    assertEquals(
        List.of("a-model", "b-model"),
        models.listModels("https://api.router0.smalltech.in/v1/", "key-12345678"));
    assertEquals(List.of("https://api.router0.smalltech.in/v1/models"), urls);
  }

  @Test
  void anUnreadableModelListIsEmpty() {
    OpenAiCompatibleClient broken =
        new OpenAiCompatibleClient(RestClient.builder(), new ObjectMapper()) {
          @Override
          protected String get(String url, String apiKey) {
            throw new org.springframework.web.client.ResourceAccessException("timeout");
          }
        };

    assertTrue(broken.listModels("https://h/v1", "k").isEmpty());
    assertTrue(broken.listModels("", "k").isEmpty());
  }
}
