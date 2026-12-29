package org.smalltech.hashtaglocal_backend.service.news;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.service.ai.Router0Properties;
import org.smalltech.hashtaglocal_backend.service.ai.SecretRedactor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Searches the web through router0's {@code POST /v1/search}, with the same key as all other AI
 * calls. Which search provider answers is router0's business.
 */
@Component
class NewsSearchClient {

  /** After about ten results the whole web has little left that fits… */
  static final int WEB_RESULTS = 10;

  /** …a few chosen sites still do; this is also router0's limit. The price is the same. */
  static final int SITE_RESULTS = 20;

  private static final String COUNTRY = "IN";
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  // router0 gives each provider 30 seconds and may try a second one.
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(90);

  /** A search that failed; the message is safe to show to Ops. */
  static class SearchException extends RuntimeException {
    SearchException(String message) {
      super(message);
    }
  }

  private final Router0Properties router0;
  private final RestClient restClient;
  private final ObjectMapper objectMapper;
  private final Duration retryWait;

  @Autowired
  NewsSearchClient(
      Router0Properties router0, RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
    this(router0, restClientBuilder, objectMapper, Duration.ofSeconds(10));
  }

  NewsSearchClient(
      Router0Properties router0,
      RestClient.Builder restClientBuilder,
      ObjectMapper objectMapper,
      Duration retryWait) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
    requestFactory.setReadTimeout(READ_TIMEOUT);
    this.router0 = router0;
    this.restClient = restClientBuilder.clone().requestFactory(requestFactory).build();
    this.objectMapper = objectMapper;
    this.retryWait = retryWait;
  }

  /**
   * Pages that match, best first, with their text. Tries a second time after a short outage,
   * because what a last-day search misses today may not be found tomorrow.
   *
   * @param sites only these sites; empty for the whole web
   */
  List<NewsPage> search(String query, List<String> sites, NewsPeriod period) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("query", query);
    body.put("country", COUNTRY);
    body.put("max_results", sites.isEmpty() ? WEB_RESULTS : SITE_RESULTS);
    body.put("search_recency_filter", period == NewsPeriod.DAY ? "day" : "week");
    body.put("include_raw_content", true);
    if (!sites.isEmpty()) {
      body.put("search_domain_filter", sites);
    }
    try {
      String answer = sendTwice(body);
      return pages(objectMapper.readTree(answer == null ? "" : answer));
    } catch (RestClientResponseException e) {
      throw new SearchException(
          "router0 answered " + e.getStatusCode().value() + ": " + errorMessage(e));
    } catch (RestClientException e) {
      Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
      throw new SearchException("router0 could not be reached: " + cause.getMessage());
    } catch (java.io.IOException e) {
      throw new SearchException("router0's answer could not be read");
    }
  }

  private String sendTwice(Map<String, Object> body) {
    try {
      return send(body);
    } catch (HttpServerErrorException
        | HttpClientErrorException.TooManyRequests
        | ResourceAccessException e) {
      try {
        Thread.sleep(retryWait);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw e;
      }
      return send(body);
    }
  }

  /** Sends the search; the key goes in a header, never in the URL. */
  String send(Map<String, Object> body) {
    return restClient
        .post()
        .uri(router0.getBaseUrl().replaceFirst("/+$", "") + "/search")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + router0.getApiKey())
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .body(String.class);
  }

  static List<NewsPage> pages(JsonNode response) {
    if (!response.path("results").isArray()) {
      throw new SearchException("router0's answer has no results list");
    }
    List<NewsPage> pages = new ArrayList<>();
    for (JsonNode result : response.path("results")) {
      String text = result.path("raw_content").asText("");
      boolean fullText = !text.isBlank();
      String shown = fullText ? text : result.path("snippet").asText("");
      NewsLinks.clean(result.path("url").asText(null))
          .ifPresent(
              url ->
                  pages.add(
                      new NewsPage(
                          url,
                          result.path("title").asText(""),
                          shown,
                          fullText,
                          date(result.path("date").asText(null)))));
    }
    return pages;
  }

  private static LocalDate date(String value) {
    try {
      return value == null ? null : LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private String errorMessage(RestClientResponseException e) {
    String message = "";
    try {
      message =
          objectMapper.readTree(e.getResponseBodyAsString()).path("error").path("message").asText();
    } catch (java.io.IOException ignored) {
      // Not JSON: the status says enough.
    }
    if (message.isBlank()) {
      message = e.getStatusText();
    }
    String safe = SecretRedactor.redact(message, router0.getApiKey());
    return safe.length() <= 300 ? safe : safe.substring(0, 300);
  }
}
