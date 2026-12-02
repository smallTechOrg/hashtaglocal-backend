package org.smalltech.hashtaglocal_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.model.response.AiConnectionTestData;
import org.smalltech.hashtaglocal_backend.model.response.AiProviderData;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiResult;
import org.springframework.stereotype.Service;

/**
 * The AI connection for the Ops Dashboard: which router0 endpoint and model every AI feature uses,
 * whether a key is configured, and a one-call test. Nothing is editable here: the key comes from
 * Secret Manager ({@code ROUTER0_API_KEY}) and the model from {@code ROUTER0_MODEL}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AiProviderService {

  static final String TEST_PROMPT = "Reply with the single word OK.";
  static final int TEST_MAX_TOKENS = 32;

  private final AiClient ai;

  public AiProviderData get() {
    return AiProviderData.builder()
        .provider("router0")
        .endpoint(ai.endpoint())
        .model(ai.model())
        .configured(ai.isConfigured())
        .build();
  }

  /** One minimal call to router0. Never throws for a provider failure. */
  public AiConnectionTestData test() {
    long start = System.nanoTime();
    AiResult result = ai.test(TEST_PROMPT, TEST_MAX_TOKENS);
    long latencyMs = (System.nanoTime() - start) / 1_000_000;
    boolean connected = result.isSuccess() || result.failure() == AiFailure.INVALID_RESPONSE;
    String message =
        connected
            ? "Connected to router0 (" + ai.model() + ")"
            : AiClient.describe(result.failure()) + ": " + result.detail();
    log.info("AI connection test {}: {}", ai.label(), connected ? "ok" : result.failure());
    return AiConnectionTestData.builder()
        .success(connected)
        .name("router0")
        .endpoint(ai.endpoint())
        .model(ai.model())
        .latencyMs(latencyMs)
        .message(message)
        .build();
  }
}
