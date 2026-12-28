package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.service.ai.Router0Properties;
import org.smalltech.hashtaglocal_backend.service.news.NewsSearchClient.SearchException;
import org.springframework.web.client.RestClient;

/** Against a small local server that stands in for router0. */
class NewsSearchClientTest {

  private static final String KEY = "test-key-for-search";

  private final ObjectMapper mapper = new ObjectMapper();
  private final AtomicReference<JsonNode> sent = new AtomicReference<>();
  private final AtomicReference<String> authorization = new AtomicReference<>();
  private HttpServer server;
  private final AtomicInteger calls = new AtomicInteger();
  private int firstStatus;
  private int status = 200;
  private String answer;
  private NewsSearchClient client;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/search",
        exchange -> {
          sent.set(mapper.readTree(exchange.getRequestBody()));
          authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
          byte[] body = answer.getBytes(StandardCharsets.UTF_8);
          calls.incrementAndGet();
          exchange.sendResponseHeaders(
              calls.get() == 1 && firstStatus != 0 ? firstStatus : status, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    Router0Properties router0 = new Router0Properties();
    router0.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
    router0.setApiKey(KEY);
    client = new NewsSearchClient(router0, RestClient.builder(), mapper, Duration.ZERO);
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void asksForTheLastWeekWithThePageText() {
    answer = "{\"object\":\"search\",\"results\":[]}";

    assertThat(client.search("road closed", "IN", List.of(), NewsPeriod.WEEK)).isEmpty();

    assertThat(authorization.get()).isEqualTo("Bearer " + KEY);
    assertThat(sent.get().path("query").asText()).isEqualTo("road closed");
    assertThat(sent.get().path("country").asText()).isEqualTo("IN");
    assertThat(sent.get().path("search_recency_filter").asText()).isEqualTo("week");
    assertThat(sent.get().path("include_raw_content").asBoolean()).isTrue();
    assertThat(sent.get().path("max_results").asInt()).isEqualTo(10);
    assertThat(sent.get().has("search_domain_filter")).isFalse();
  }

  @Test
  void canSearchOnlySomeSitesForTheLastDay() {
    answer = "{\"results\":[]}";
    client.search("power cut", "IN", List.of("bescom.karnataka.gov.in"), NewsPeriod.DAY);
    assertThat(sent.get().path("search_domain_filter").toString())
        .isEqualTo("[\"bescom.karnataka.gov.in\"]");
    assertThat(sent.get().path("max_results").asInt()).isEqualTo(20);
    assertThat(sent.get().path("search_recency_filter").asText()).isEqualTo("day");
  }

  @Test
  void readsResultsAndFallsBackToTheExtract() {
    answer =
        """
        {"object":"search","id":"1","results":[
          {"title":"A","url":"https://a.com/1?utm_source=x","snippet":"short","date":"2026-12-28",
           "raw_content":"the whole text"},
          {"title":"B","url":"https://b.com/2","snippet":"only this","date":null,"raw_content":null},
          {"title":"C","url":"javascript:alert(1)","snippet":"x","date":null,"raw_content":"x"}]}
        """;

    assertThat(client.search("q", "IN", List.of(), NewsPeriod.WEEK))
        .containsExactly(
            new NewsPage(
                "https://a.com/1", "A", "the whole text", true, LocalDate.of(2026, 12, 28)),
            new NewsPage("https://b.com/2", "B", "only this", false, null));
  }

  @Test
  void anErrorSaysWhatRouter0SaidButNeverTheKey() {
    status = 404;
    answer =
        "{\"error\":{\"code\":\"search_not_configured\",\"message\":\"No search key for "
            + KEY
            + "\"}}";
    assertThatThrownBy(() -> client.search("q", "IN", List.of(), NewsPeriod.WEEK))
        .isInstanceOf(SearchException.class)
        .hasMessageContaining("404")
        .hasMessageContaining("No search key")
        .hasMessageNotContaining(KEY);
  }

  @Test
  void anAnswerWithoutResultsIsAnErrorNotAnEmptyList() {
    answer = "{\"unexpected\":true}";
    assertThatThrownBy(() -> client.search("q", "IN", List.of(), NewsPeriod.WEEK))
        .isInstanceOf(SearchException.class);
    for (String bad : List.of("<html>gateway</html>", "")) {
      answer = bad;
      assertThatThrownBy(() -> client.search("q", "IN", List.of(), NewsPeriod.WEEK))
          .isInstanceOf(SearchException.class);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 502})
  void aShortOutageIsTriedAgain(int code) {
    firstStatus = code;
    answer = "{\"results\":[]}";
    assertThat(client.search("q", "IN", List.of(), NewsPeriod.DAY)).isEmpty();
    assertThat(calls.get()).isEqualTo(2);
  }

  @Test
  void aRefusedKeyIsSaidPlainly() {
    status = 401;
    answer = "";
    assertThatThrownBy(() -> client.search("q", "IN", List.of(), NewsPeriod.WEEK))
        .isInstanceOf(SearchException.class)
        .hasMessageContaining("401")
        .hasMessageContaining("Unauthorized");
    assertThat(calls.get()).isEqualTo(1);
  }

  @Test
  void anUnreachableRouter0IsASearchError() {
    server.stop(0);
    assertThatThrownBy(() -> client.search("q", "IN", List.of(), NewsPeriod.WEEK))
        .isInstanceOf(SearchException.class)
        .hasMessageContaining("could not be reached");
  }
}
