package org.smalltech.hashtaglocal_backend.service.bbmp;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * {@code portalissue.bbmp}: the #local account on the BBMP portal (SmartOne) that files complaints
 * from the Ops Review page, so reviewers do not type it each time. A login sent with a report wins
 * over this one. Never returned by any API.
 */
@Configuration
@ConfigurationProperties(prefix = "portalissue.bbmp")
@Data
public class BbmpLoginProperties {

  /** {@code BBMP_USERNAME}, a GitHub Environment secret. */
  private String username = "";

  /**
   * {@code BBMP_PASSWORD}. On Cloud Run it is mounted from Secret Manager ({@code
   * hashtaglocal-bbmp-password}, staging {@code hashtaglocal-staging-bbmp-password}), never a plain
   * env var.
   */
  @ToString.Exclude private String password = "";

  /** True when both the username and the password are set. */
  public boolean isConfigured() {
    return username != null && !username.isBlank() && password != null && !password.isBlank();
  }
}
