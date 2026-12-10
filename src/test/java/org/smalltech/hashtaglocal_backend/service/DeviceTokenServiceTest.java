package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.Platform;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;

class DeviceTokenServiceTest {

  private UserAuthSessionRepository sessionRepository;
  private DeviceTokenService service;
  private UserAuthSessionEntity session;

  @BeforeEach
  void setUp() {
    sessionRepository = mock(UserAuthSessionRepository.class);
    service = new DeviceTokenService(sessionRepository);
    UserEntity user = new UserEntity();
    user.setId(7L);
    session = UserAuthSessionEntity.builder().id(42L).user(user).accessToken("access").build();
    when(sessionRepository.findByAccessToken("access")).thenReturn(Optional.of(session));
  }

  @Test
  void registerClearsOnlyThisTokenFromOtherSessions() {
    service.register("access", "phone-2-token", Platform.ANDROID);

    // Only this device's token is taken off other sessions, so the user's first phone keeps its own.
    verify(sessionRepository).clearNotificationTokenFromOtherSessions("phone-2-token", 42L);
    assertEquals("phone-2-token", session.getNotificationToken());
    assertEquals(Platform.ANDROID, session.getPlatform());
    verify(sessionRepository).save(session);
  }

  @Test
  void registerWithoutDeviceIdSkipsSameDeviceClear() {
    service.register("access", "phone-2-token", Platform.ANDROID);

    verify(sessionRepository, never())
        .clearNotificationTokenFromSameDeviceSessions(anyLong(), anyString(), anyLong());
  }

  @Test
  void registerClearsOlderTokenOnSameDeviceSessions() {
    session.setDeviceId("phone-1");

    service.register("access", "phone-1-new-token", Platform.IOS);

    // The same phone's older session (old token after a reinstall) is cleared; other phones have
    // a different device id and are not touched.
    verify(sessionRepository).clearNotificationTokenFromOtherSessions("phone-1-new-token", 42L);
    verify(sessionRepository).clearNotificationTokenFromSameDeviceSessions(7L, "phone-1", 42L);
    assertEquals("phone-1-new-token", session.getNotificationToken());
    verify(sessionRepository).save(session);
  }

  @Test
  void registerWithNoTokenClearsNothing() {
    session.setDeviceId("phone-1");

    service.register("access", null, Platform.IOS);

    verify(sessionRepository, never()).clearNotificationTokenFromOtherSessions(anyString(), anyLong());
    verify(sessionRepository, never())
        .clearNotificationTokenFromSameDeviceSessions(anyLong(), anyString(), anyLong());
    verify(sessionRepository).save(any());
  }
}
