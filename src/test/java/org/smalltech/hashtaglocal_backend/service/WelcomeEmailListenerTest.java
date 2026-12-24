package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import java.net.SocketTimeoutException;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.smalltech.hashtaglocal_backend.event.UserSignedUpEvent;
import org.smalltech.hashtaglocal_backend.service.mail0.Mail0Client;
import org.smalltech.hashtaglocal_backend.service.mail0.Mail0Properties;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** The welcome email as mail0 receives it, and what happens when mail0 does not take it. */
@ExtendWith(OutputCaptureExtension.class)
class WelcomeEmailListenerTest {

  private static final String ADDRESS = "asha@example.com";

  private final Mail0Properties properties = new Mail0Properties();
  private MockRestServiceServer mail0;
  private WelcomeEmailListener listener;

  @BeforeEach
  void setUp() {
    properties.setToken("m0-sk-test");
    Mail0Client client = new Mail0Client(properties, RestClient.builder());
    RestClient.Builder builder = RestClient.builder();
    mail0 = MockRestServiceServer.bindTo(builder).build();
    ReflectionTestUtils.setField(client, "restClient", builder.build());
    listener = new WelcomeEmailListener(client);
  }

  @Test
  void aNewUserGetsOneWelcomeEmail() {
    mail0
        .expect(requestTo("https://mail0.smalltech.in/v1/messages"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer m0-sk-test"))
        .andExpect(header("Idempotency-Key", "welcome-user-42"))
        // Every field: mail0 refuses a message that has one it does not know.
        .andExpect(jsonPath("$.length()").value(7))
        .andExpect(jsonPath("$.from").value("#local <tools@smalltech.in>"))
        .andExpect(jsonPath("$.to").value(Matchers.contains(ADDRESS)))
        .andExpect(jsonPath("$.reply_to").value("contact@smalltech.in"))
        .andExpect(jsonPath("$.subject").value("Welcome to #local"))
        .andExpect(jsonPath("$.tags").value(Matchers.contains("welcome")))
        .andExpect(content().string(Matchers.containsString("https://local.smalltech.in")))
        .andExpect(content().string(Matchers.not(Matchers.containsString("%s"))))
        .andRespond(
            withStatus(HttpStatus.ACCEPTED)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"id\":\"msg_1\",\"status\":\"queued\"}"));

    listener.onSignedUp(new UserSignedUpEvent(42L, ADDRESS));

    mail0.verify();
  }

  @Test
  void aRefusalNeverReachesTheUserAndTheLogDoesNotNameThem(CapturedOutput output) {
    mail0
        .expect(requestTo(Matchers.anything()))
        .andRespond(
            withStatus(HttpStatus.UNPROCESSABLE_ENTITY).body("{\"error\":\"" + ADDRESS + "\"}"));

    assertDoesNotThrow(() -> listener.onSignedUp(new UserSignedUpEvent(42L, ADDRESS)));

    mail0.verify();
    assertTrue(output.getAll().contains("refused by mail0 (HTTP 422) | user id 42"));
    assertTrue(!output.getAll().contains(ADDRESS));
  }

  @Test
  void anUnreachableMail0NeverReachesTheUser() {
    mail0
        .expect(requestTo(Matchers.anything()))
        .andRespond(withException(new SocketTimeoutException("timed out")));

    assertDoesNotThrow(() -> listener.onSignedUp(new UserSignedUpEvent(42L, ADDRESS)));

    mail0.verify();
  }

  @Test
  void withoutATokenNothingIsSent() {
    properties.setToken(" ");

    listener.onSignedUp(new UserSignedUpEvent(42L, ADDRESS));

    mail0.verify(); // no request was expected, and none came
  }
}
