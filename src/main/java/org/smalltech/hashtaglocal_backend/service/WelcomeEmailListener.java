package org.smalltech.hashtaglocal_backend.service;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.event.UserSignedUpEvent;
import org.smalltech.hashtaglocal_backend.service.mail0.Mail0Client;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClientResponseException;

/**
 * Sends the welcome email once a new account is committed. It runs inside the sign-up request,
 * because Cloud Run gives a background thread no CPU after the response. There is one attempt: when
 * it fails, the person is signed in all the same and gets no welcome email.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WelcomeEmailListener {

  static final String FROM = "#local <tools@smalltech.in>"; // an address mail0 may send as
  static final String REPLY_TO = "contact@smalltech.in";
  static final String SUBJECT = "Welcome to #local";

  private final Mail0Client mail0;

  @Value("${share.web-base-url:https://local.smalltech.in}")
  private String siteUrl = "https://local.smalltech.in";

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onSignedUp(UserSignedUpEvent event) {
    if (!mail0.isConfigured()) {
      return;
    }
    try {
      String id = mail0.send(message(event.email()), "welcome-user-" + event.userId());
      log.info("Welcome email queued | user id {} | mail0 id {}", event.userId(), id);
    } catch (RestClientResponseException e) {
      // Not the answer's text: it can name the address.
      log.warn(
          "Welcome email refused by mail0 (HTTP {}) | user id {}",
          e.getStatusCode().value(),
          event.userId());
    } catch (Exception e) {
      log.warn(
          "Welcome email not sent: {} | user id {}", e.getClass().getSimpleName(), event.userId());
    }
  }

  private Mail0Client.Message message(String to) {
    String text =
        """
        Hi,

        Welcome to #local, where neighbours fix things together.

        Here is what you can do:
        - Report a civic issue near you, such as a pothole or uncollected garbage.
        - See what others have reported, and confirm it.
        - Find community events around you.

        Have a look at your neighbourhood: %s

        Questions or ideas? Just reply to this email.

        The #local team
        """
            .formatted(siteUrl);
    String html =
        """
        <div style="font-family:Arial,Helvetica,sans-serif;font-size:16px;line-height:1.5;color:#222;max-width:560px">
        <p>Hi,</p>
        <p>Welcome to #local, where neighbours fix things together.</p>
        <p>Here is what you can do:</p>
        <ul>
        <li>Report a civic issue near you, such as a pothole or uncollected garbage.</li>
        <li>See what others have reported, and confirm it.</li>
        <li>Find community events around you.</li>
        </ul>
        <p><a href="%s">Have a look at your neighbourhood</a></p>
        <p>Questions or ideas? Just reply to this email.</p>
        <p>The #local team</p>
        </div>
        """
            .formatted(siteUrl);
    return new Mail0Client.Message(
        FROM, List.of(to), REPLY_TO, SUBJECT, html, text, List.of("welcome"));
  }
}
