package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.AiModelSettingEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.response.AiConnectionTestData;
import org.smalltech.hashtaglocal_backend.model.response.AiProviderData;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiModelSettings;
import org.smalltech.hashtaglocal_backend.service.ai.AiResult;
import org.springframework.http.HttpStatus;

class AiProviderServiceTest {

  private final AiClient ai = mock(AiClient.class);
  private final AiModelSettings settings = mock(AiModelSettings.class);
  private final UserRepository users = mock(UserRepository.class);
  private final AiProviderService service = new AiProviderService(ai, settings, users);

  @BeforeEach
  void setUp() {
    when(ai.model()).thenReturn("gemini-4-argon");
    when(ai.endpoint()).thenReturn("https://api.router0.smalltech.in/v1");
    when(ai.isConfigured()).thenReturn(true);
    when(settings.current())
        .thenReturn(
            new AiModelSettings.Current("gemini-4-argon", AiModelSettings.Source.ENV, null, null));
    when(settings.envModel()).thenReturn("gemini-4-argon");
  }

  @Test
  void testWithoutAModelUsesTheCurrentOneAndReturnsASample() {
    when(ai.test(eq("gemini-4-argon"), anyString(), anyInt())).thenReturn(AiResult.success("OK"));

    AiConnectionTestData result = service.test(null);

    assertTrue(result.isSuccess());
    assertEquals("gemini-4-argon", result.getModel());
    assertEquals("OK", result.getSample());
    assertNull(result.getFailure());
  }

  @Test
  void testWithAnUnknownModelShowsRouter0sError() {
    when(ai.test(eq("bogus"), anyString(), anyInt()))
        .thenReturn(
            AiResult.failure(
                AiFailure.MODEL_UNAVAILABLE, "404 model_not_found: model 'bogus' not found"));

    AiConnectionTestData result = service.test(" bogus ");

    assertFalse(result.isSuccess());
    assertEquals("bogus", result.getModel());
    assertEquals("MODEL_UNAVAILABLE", result.getFailure());
    assertTrue(result.getMessage().contains("model_not_found"), result.getMessage());
    assertNull(result.getSample());
  }

  @Test
  void saveTestsFirstAndStoresOnlyOnSuccess() {
    when(ai.test(eq("claude-haiku-5-5"), anyString(), anyInt())).thenReturn(AiResult.success("OK"));

    service.setModel(" claude-haiku-5-5 ", 9L);

    verify(settings).save("claude-haiku-5-5", 9L);
  }

  @Test
  void aModelRouter0RejectsIsNotSaved() {
    when(ai.test(eq("not-allowed"), anyString(), anyInt()))
        .thenReturn(
            AiResult.failure(AiFailure.MODEL_UNAVAILABLE, "403 model_not_allowed: not allowed"));

    AiProviderService.ModelRejectedException e =
        assertThrows(
            AiProviderService.ModelRejectedException.class,
            () -> service.setModel("not-allowed", 9L));

    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, e.getStatus());
    assertTrue(e.getMessage().contains("model_not_allowed"), e.getMessage());
    verify(settings, never()).save(any(), any());
  }

  @Test
  void anEmptyReplyStillCountsAsTheModelWorking() {
    when(ai.test(eq("terse"), anyString(), anyInt()))
        .thenReturn(AiResult.failure(AiFailure.INVALID_RESPONSE, "reply had no text"));

    service.setModel("terse", 9L);

    verify(settings).save("terse", 9L);
  }

  @Test
  void useServerDefaultStoresARevertOnlyWhenOneIsSet() {
    service.useServerDefault(9L);
    verify(settings, never()).save(any(), any());

    when(settings.current())
        .thenReturn(new AiModelSettings.Current("db", AiModelSettings.Source.DATABASE, 9L, null));
    service.useServerDefault(9L);
    verify(settings).save(null, 9L);
  }

  @Test
  void getReportsTheSourceAndWhoChangedIt() {
    when(settings.current())
        .thenReturn(
            new AiModelSettings.Current("db-model", AiModelSettings.Source.DATABASE, 9L, null));
    when(settings.history())
        .thenReturn(
            List.of(
                AiModelSettingEntity.builder()
                    .model("db-model")
                    .previousModel("gemini-4-argon")
                    .changedBy(9L)
                    .build()));
    when(users.findAllById(any()))
        .thenReturn(List.of(UserEntity.builder().id(9L).username("ops-admin").build()));

    AiProviderData data = service.get();

    assertEquals("db-model", data.getModel());
    assertEquals("database", data.getModelSource());
    assertEquals("gemini-4-argon", data.getEnvModel());
    assertEquals("ops-admin", data.getHistory().get(0).getChangedByName());
    assertEquals("gemini-4-argon", data.getHistory().get(0).getPreviousModel());
  }
}
