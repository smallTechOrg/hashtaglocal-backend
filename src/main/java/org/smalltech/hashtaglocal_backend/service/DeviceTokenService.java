package org.smalltech.hashtaglocal_backend.service;

import jakarta.transaction.Transactional;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.model.Platform;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.springframework.stereotype.Service;

@Service
public class DeviceTokenService {

  private final UserAuthSessionRepository userAuthSessionRepository;

  public DeviceTokenService(UserAuthSessionRepository userAuthSessionRepository) {
    this.userAuthSessionRepository = userAuthSessionRepository;
  }

  @Transactional
  public void register(String accessToken, String notificationToken, Platform platform) {
    UserAuthSessionEntity session =
        userAuthSessionRepository
            .findByAccessToken(accessToken)
            .orElseThrow(() -> new RuntimeException("Session not found"));

    // A device that logs in again gets a new session but keeps its token: take the token off its
    // older sessions so it is not notified twice. Only this token is cleared, so the user's other
    // phones and tablets on the same platform keep getting notifications.
    if (notificationToken != null) {
      userAuthSessionRepository.clearNotificationTokenFromOtherSessions(
          notificationToken, session.getId());
      // The same device may still have an older session holding an older token (after a reinstall
      // or a token rotation): clear it too. Sessions without a device id are left alone.
      if (session.getDeviceId() != null) {
        userAuthSessionRepository.clearNotificationTokenFromSameDeviceSessions(
            session.getUser().getId(), session.getDeviceId(), session.getId());
      }
    }

    session.setNotificationToken(notificationToken);
    session.setPlatform(platform);
    userAuthSessionRepository.save(session);
  }

  @Transactional
  public void remove(String accessToken) {
    UserAuthSessionEntity session =
        userAuthSessionRepository
            .findByAccessToken(accessToken)
            .orElseThrow(() -> new RuntimeException("Session not found"));
    session.setNotificationToken(null);
    session.setIsActive(false);
    userAuthSessionRepository.save(session);
  }
}
