package org.smalltech.hashtaglocal_backend.service.mail0;

import java.time.Duration;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Sends email through mail0's {@code POST /v1/messages}. mail0 queues it and delivers it itself.
 */
@Component
public class Mail0Client {

  // Somebody waits for the request this runs in: mail0 may cost them a few seconds, not more.
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

  private final Mail0Properties properties;
  private final RestClient restClient;

  public Mail0Client(Mail0Properties properties, RestClient.Builder restClientBuilder) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
    requestFactory.setReadTimeout(READ_TIMEOUT);
    this.properties = properties;
    this.restClient = restClientBuilder.clone().requestFactory(requestFactory).build();
  }

  public record Message(
      String from,
      List<String> to,
      String reply_to,
      String subject,
      String html,
      String text,
      List<String> tags) {}

  private record Accepted(String id) {}

  public boolean isConfigured() {
    return properties.hasToken();
  }

  /**
   * Hands the message to mail0 and returns mail0's id for it. The same key within 24 hours never
   * makes a second message, also when the HTTP client itself repeats the request.
   *
   * @throws RestClientException when mail0 refuses the message or can't be reached
   */
  public String send(Message message, String idempotencyKey) {
    Accepted accepted =
        restClient
            .post()
            .uri(properties.getBaseUrl().replaceAll("/+$", "") + "/messages")
            .headers(h -> h.setBearerAuth(properties.getToken().strip()))
            .header("Idempotency-Key", idempotencyKey)
            .contentType(MediaType.APPLICATION_JSON)
            .body(message)
            .retrieve()
            .body(Accepted.class);
    return accepted == null ? null : accepted.id();
  }
}
