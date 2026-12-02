package org.smalltech.hashtaglocal_backend.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.AiModelSettingEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.smalltech.hashtaglocal_backend.model.response.AiConnectionTestData;
import org.smalltech.hashtaglocal_backend.model.response.AiModelChangeData;
import org.smalltech.hashtaglocal_backend.model.response.AiProviderData;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiModelSettings;
import org.smalltech.hashtaglocal_backend.service.ai.AiResult;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The AI connection for the Ops Dashboard: which router0 endpoint and model every AI feature uses,
 * whether a key is configured, a one-call test, and changing the model. The key is never editable
 * here: it comes from Secret Manager ({@code ROUTER0_API_KEY}). The model can be set here (stored
 * in {@code ai_model_settings}, see {@link AiModelSettings}); otherwise it is {@code
 * ROUTER0_MODEL}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AiProviderService {

  static final String TEST_PROMPT = "Reply with the single word OK.";
  static final int TEST_MAX_TOKENS = 32;
  static final int MAX_SAMPLE = 120;

  /** router0 did not accept the model on Save, so nothing was changed. 422 AI_MODEL_REJECTED. */
  public static class ModelRejectedException extends DownstreamServiceException {
    public ModelRejectedException(String message) {
      super(HttpStatus.UNPROCESSABLE_ENTITY, "AI_MODEL_REJECTED", message);
    }
  }

  private final AiClient ai;
  private final AiModelSettings settings;
  private final UserRepository users;

  public AiProviderData get() {
    AiModelSettings.Current current = settings.current();
    return AiProviderData.builder()
        .provider("router0")
        .endpoint(ai.endpoint())
        .model(current.model())
        .modelSource(current.source().name().toLowerCase())
        .envModel(settings.envModel())
        .configured(ai.isConfigured())
        .history(history())
        .build();
  }

  /** One minimal call to router0 with the current model. Never throws for a provider failure. */
  public AiConnectionTestData test() {
    return test(null);
  }

  /**
   * One minimal call to router0 with {@code model} (the current model when blank). Never throws for
   * a provider failure: the result says what router0 answered.
   */
  public AiConnectionTestData test(String model) {
    String target = model == null || model.isBlank() ? ai.model() : model.trim();
    long start = System.nanoTime();
    AiResult result = ai.test(target, TEST_PROMPT, TEST_MAX_TOKENS);
    long latencyMs = (System.nanoTime() - start) / 1_000_000;
    // An empty reply still proves router0 accepted the key and the model.
    boolean connected = result.isSuccess() || result.failure() == AiFailure.INVALID_RESPONSE;
    String message =
        connected
            ? "Connected to router0 (" + target + ")"
            : AiClient.describe(result.failure()) + ": " + result.detail();
    log.info("AI connection test router0/{}: {}", target, connected ? "ok" : result.failure());
    return AiConnectionTestData.builder()
        .success(connected)
        .name("router0")
        .endpoint(ai.endpoint())
        .model(target)
        .latencyMs(latencyMs)
        .message(message)
        .sample(result.isSuccess() ? sample(result.text()) : null)
        .failure(connected ? null : result.failure().name())
        .build();
  }

  /**
   * Makes {@code model} the one every AI feature uses, after one real test call to router0 with it.
   * Records who changed it.
   *
   * @throws ModelRejectedException when the test call fails; nothing is changed
   */
  public AiProviderData setModel(String model, Long adminUserId) {
    String target = model.trim();
    AiConnectionTestData test = test(target);
    if (!test.isSuccess()) {
      log.warn(
          "AI: admin user {} could not set model {}: {}", adminUserId, target, test.getMessage());
      throw new ModelRejectedException(
          "Not saved: the test call with " + target + " failed. " + test.getMessage());
    }
    settings.save(target, adminUserId);
    return get();
  }

  /** Goes back to the server default ({@code ROUTER0_MODEL}). Records who did it. */
  public AiProviderData useServerDefault(Long adminUserId) {
    if (settings.current().source() != AiModelSettings.Source.ENV) {
      settings.save(null, adminUserId);
    }
    return get();
  }

  /** Model ids router0 offers this key; suggestions only, possibly empty. */
  public List<String> availableModels() {
    return ai.availableModels();
  }

  private List<AiModelChangeData> history() {
    List<AiModelSettingEntity> rows = settings.history();
    Map<Long, String> names;
    try {
      names =
          users
              .findAllById(
                  rows.stream()
                      .map(AiModelSettingEntity::getChangedBy)
                      .filter(Objects::nonNull)
                      .distinct()
                      .toList())
              .stream()
              .filter(u -> u.getUsername() != null)
              .collect(Collectors.toMap(UserEntity::getId, UserEntity::getUsername, (a, b) -> a));
    } catch (RuntimeException e) {
      names = Map.of();
    }
    Function<Long, String> name = names::get;
    return rows.stream()
        .map(
            row ->
                AiModelChangeData.builder()
                    .model(row.getModel())
                    .previousModel(row.getPreviousModel())
                    .changedBy(row.getChangedBy())
                    .changedByName(
                        row.getChangedBy() == null ? null : name.apply(row.getChangedBy()))
                    .changedAt(row.getChangedAt())
                    .build())
        .toList();
  }

  static String sample(String text) {
    if (text == null) {
      return null;
    }
    String oneLine = text.replaceAll("\\s+", " ").trim();
    return oneLine.length() <= MAX_SAMPLE ? oneLine : oneLine.substring(0, MAX_SAMPLE) + "...";
  }
}
