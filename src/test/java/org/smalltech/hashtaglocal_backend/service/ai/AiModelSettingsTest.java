package org.smalltech.hashtaglocal_backend.service.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.smalltech.hashtaglocal_backend.entity.AiModelSettingEntity;
import org.smalltech.hashtaglocal_backend.repository.AiModelSettingRepository;

class AiModelSettingsTest {

  private final AiModelSettingRepository repo = mock(AiModelSettingRepository.class);
  private final Router0Properties properties = new Router0Properties();
  private final AtomicLong now = new AtomicLong();
  private AiModelSettings settings;

  @BeforeEach
  void setUp() {
    properties.setModel("env-model");
    settings = new AiModelSettings(properties, repo);
    settings.setNanoTime(now::get);
    when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
  }

  private static AiModelSettingEntity row(String model) {
    return AiModelSettingEntity.builder().id(1L).model(model).changedBy(7L).build();
  }

  @Test
  void withNothingStoredTheEnvModelIsUsed() {
    when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

    assertEquals("env-model", settings.model());
    assertEquals(AiModelSettings.Source.ENV, settings.current().source());
  }

  @Test
  void aStoredModelWinsOverTheEnv() {
    when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.of(row("db-model")));

    assertEquals("db-model", settings.model());
    assertEquals(AiModelSettings.Source.DATABASE, settings.current().source());
    assertEquals(7L, settings.current().changedBy());
  }

  @Test
  void aStoredNullMeansBackToTheEnv() {
    when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.of(row(null)));

    assertEquals("env-model", settings.model());
    assertEquals(AiModelSettings.Source.ENV, settings.current().source());
  }

  @Test
  void theValueIsCachedBrieflyThenReRead() {
    when(repo.findFirstByOrderByIdDesc())
        .thenReturn(Optional.of(row("first")), Optional.of(row("second")));

    assertEquals("first", settings.model());
    now.addAndGet(AiModelSettings.CACHE_TTL.toNanos() - 1);
    assertEquals("first", settings.model());
    verify(repo, times(1)).findFirstByOrderByIdDesc();

    now.addAndGet(2);
    assertEquals("second", settings.model());
  }

  @Test
  void aDatabaseErrorKeepsTheLastKnownModel() {
    when(repo.findFirstByOrderByIdDesc())
        .thenReturn(Optional.of(row("db-model")))
        .thenThrow(new RuntimeException("db down"));

    assertEquals("db-model", settings.model());
    now.addAndGet(AiModelSettings.CACHE_TTL.toNanos() + 1);
    assertEquals("db-model", settings.model());
  }

  @Test
  void aDatabaseErrorBeforeAnyReadFallsBackToTheEnv() {
    when(repo.findFirstByOrderByIdDesc()).thenThrow(new RuntimeException("db down"));

    assertEquals("env-model", settings.model());
  }

  @Test
  void savingRecordsWhoAndThePreviousModelAndTakesEffectAtOnce() {
    when(repo.findFirstByOrderByIdDesc())
        .thenReturn(Optional.empty(), Optional.of(row("new-model")));
    assertEquals("env-model", settings.model());

    settings.save("new-model", 42L);

    ArgumentCaptor<AiModelSettingEntity> saved =
        ArgumentCaptor.forClass(AiModelSettingEntity.class);
    verify(repo).save(saved.capture());
    assertEquals("new-model", saved.getValue().getModel());
    assertEquals("env-model", saved.getValue().getPreviousModel());
    assertEquals(42L, saved.getValue().getChangedBy());
    // No wait for the cache: the saving instance re-reads at once.
    assertEquals("new-model", settings.model());
  }

  @Test
  void envOnlyIgnoresTheDatabaseAndCannotSave() {
    AiModelSettings envOnly = AiModelSettings.envOnly(properties);

    assertEquals("env-model", envOnly.model());
    assertThrows(IllegalStateException.class, () -> envOnly.save("x", 1L));
  }
}
