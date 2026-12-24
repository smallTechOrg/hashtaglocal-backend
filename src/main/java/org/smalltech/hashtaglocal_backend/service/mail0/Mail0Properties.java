package org.smalltech.hashtaglocal_backend.service.mail0;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** {@code mail0}: smallTech's email service. With no token, nothing is sent through it. */
@Configuration
@ConfigurationProperties(prefix = "mail0")
@Data
public class Mail0Properties {

  /** {@code /messages} is appended. */
  private String baseUrl = "https://mail0.smalltech.in/v1";

  /**
   * API token ({@code MAIL0_TOKEN}), made on mail0's Tokens page. On Cloud Run it is mounted from
   * Secret Manager ({@code hashtaglocal-mail0-token}, staging {@code
   * hashtaglocal-staging-mail0-token}), never a plain env var.
   */
  @ToString.Exclude private String token = "";

  public boolean hasToken() {
    return token != null && !token.isBlank();
  }
}
