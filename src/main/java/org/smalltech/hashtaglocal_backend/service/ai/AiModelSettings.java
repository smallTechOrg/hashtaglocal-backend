package org.smalltech.hashtaglocal_backend.service.ai;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.entity.AiModelSettingEntity;
import org.smalltech.hashtaglocal_backend.repository.AiModelSettingRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Which router0 model every AI call uses, read at request time. An admin can set it from the Ops
 * Dashboard (stored in {@code ai_model_settings}); with nothing stored, or after "Use server
 * default", it is the {@code ROUTER0_MODEL} env var ({@link Router0Properties#getModel()}).
 *
 * <p>The stored value is cached for {@link #CACHE_TTL}, so a change made on one Cloud Run instance
 * reaches every other instance within that time, without a redeploy. The instance that saves the
 * change drops its cache at once. If the database cannot be read, the last known value is kept (or
 * the env var, before the first read), so AI keeps working.
 */
@Component
@Slf4j
public class AiModelSettings {

  static final Duration CACHE_TTL = Duration.ofSeconds(30);

  /** Where the current model comes from. */
  public enum Source {
    /** Set from the Ops Dashboard. */
    DATABASE,
    /** The {@code ROUTER0_MODEL} env var. */
    ENV
  }

  /**
   * The model in use and where it comes from; {@code changedBy}/{@code changedAt} describe the
   * newest stored change (null when there is none).
   */
  public record Current(String model, Source source, Long changedBy, LocalDateTime changedAt) {}

  private final Router0Properties properties;
  private final AiModelSettingRepository repository;
  private LongSupplier nanoTime = System::nanoTime;

  private volatile Current cached;
  private volatile long cachedAtNanos;

  @Autowired
  public AiModelSettings(Router0Properties properties, AiModelSettingRepository repository) {
    this.properties = properties;
    this.repository = repository;
  }

  /** Always the {@code ROUTER0_MODEL} env var, with no database. For tests and tools. */
  public static AiModelSettings envOnly(Router0Properties properties) {
    return new AiModelSettings(properties, null);
  }

  /** The model to send to router0 now. */
  public String model() {
    return current().model();
  }

  /** The {@code ROUTER0_MODEL} env var, used when nothing is stored. */
  public String envModel() {
    return properties.getModel();
  }

  /** The current model and its source, from the cache when it is fresh. */
  public Current current() {
    Current value = cached;
    if (value != null && nanoTime.getAsLong() - cachedAtNanos < CACHE_TTL.toNanos()) {
      return value;
    }
    return refresh();
  }

  /** Reads the stored setting now, ignoring the cache. */
  public synchronized Current refresh() {
    Current previous = cached;
    Current value;
    try {
      value = load();
    } catch (RuntimeException e) {
      log.warn("AI: could not read the stored model, keeping the last known one: {}", e.toString());
      value = previous != null ? previous : envCurrent(null);
    }
    cached = value;
    cachedAtNanos = nanoTime.getAsLong();
    if (previous != null && !Objects.equals(previous.model(), value.model())) {
      log.info(
          "AI: model is now {} (from {}), was {}",
          value.model(),
          value.source().name().toLowerCase(),
          previous.model());
    }
    return value;
  }

  /**
   * Stores {@code model} as the one to use (null: back to the env var) and records who did it. The
   * caller has already checked that router0 accepts the model.
   */
  public AiModelSettingEntity save(String model, Long changedBy) {
    if (repository == null) {
      throw new IllegalStateException("The AI model cannot be changed here");
    }
    String before = current().model();
    AiModelSettingEntity row =
        repository.save(
            AiModelSettingEntity.builder()
                .model(model)
                .previousModel(before)
                .changedBy(changedBy)
                .build());
    Current now = refresh();
    log.info(
        "AI: model changed from {} to {} (from {}) by admin user {}",
        before,
        now.model(),
        now.source().name().toLowerCase(),
        changedBy);
    return row;
  }

  /** The latest changes, newest first. */
  public List<AiModelSettingEntity> history() {
    return repository == null ? List.of() : repository.findTop10ByOrderByIdDesc();
  }

  private Current load() {
    if (repository == null) {
      return envCurrent(null);
    }
    return repository
        .findFirstByOrderByIdDesc()
        .map(
            row ->
                hasText(row.getModel())
                    ? new Current(
                        row.getModel().trim(),
                        Source.DATABASE,
                        row.getChangedBy(),
                        row.getChangedAt())
                    : envCurrent(row))
        .orElseGet(() -> envCurrent(null));
  }

  private Current envCurrent(AiModelSettingEntity lastChange) {
    return new Current(
        properties.getModel(),
        Source.ENV,
        lastChange == null ? null : lastChange.getChangedBy(),
        lastChange == null ? null : lastChange.getChangedAt());
  }

  private static boolean hasText(String s) {
    return s != null && !s.isBlank();
  }

  /** For tests: a fake clock for the cache. */
  void setNanoTime(LongSupplier nanoTime) {
    this.nanoTime = nanoTime;
  }
}
