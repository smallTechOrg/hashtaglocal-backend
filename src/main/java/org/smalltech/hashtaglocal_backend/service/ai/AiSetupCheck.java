package org.smalltech.hashtaglocal_backend.service.ai;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * At startup, says loudly when no AI is configured, and when env vars that are no longer read are
 * still set. Without this, a deployment that only had GEMINI_API_KEY / GROQ_API_KEY silently flags
 * every feed post and uses the fallback bulletin text.
 */
@Component
@Slf4j
public class AiSetupCheck {

  /** Env vars the old feed moderation and bulletin clients read; nothing reads them now. */
  static final List<String> REMOVED_ENV_VARS =
      List.of(
          "GEMINI_API_KEY",
          "FEED_MODERATION_MODEL",
          "FEED_MODERATION_ENDPOINT",
          "GROQ_API_KEY",
          "GROQ_API_URL",
          "GROQ_MODEL",
          "GROQ_REQUESTS_PER_MINUTE");

  private final AiFallbackChain chain;
  private final AiConfigResolver configResolver;
  private final Environment environment;

  public AiSetupCheck(
      AiFallbackChain chain, AiConfigResolver configResolver, Environment environment) {
    this.chain = chain;
    this.configResolver = configResolver;
    this.environment = environment;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void check() {
    List<String> stillSet =
        REMOVED_ENV_VARS.stream()
            .filter(name -> !environment.getProperty(name, "").isBlank())
            .toList();
    if (!stillSet.isEmpty()) {
      log.warn(
          "{} {} set but no longer used: all AI now uses the provider saved in the Ops Dashboard"
              + " (AI Provider page). Save the provider there, then remove these.",
          String.join(", ", stillSet),
          stillSet.size() == 1 ? "is" : "are");
    }

    boolean dashboardProvider;
    try {
      dashboardProvider = configResolver.load().isPresent();
    } catch (RuntimeException e) {
      log.warn("AI setup check: could not read the Ops Dashboard AI provider: {}", e.toString());
      return;
    }
    if (dashboardProvider) {
      log.info("AI: using the provider saved in the Ops Dashboard");
    } else if (chain.hasEnvChain()) {
      log.warn(
          "AI: no provider is saved in the Ops Dashboard; using the deprecated .env chain ({})."
              + " Save the provider in the Ops Dashboard.",
          String.join(" -> ", chain.envChainSummary()));
    } else {
      log.error(AiFallbackChain.NOT_CONFIGURED);
    }
  }
}
