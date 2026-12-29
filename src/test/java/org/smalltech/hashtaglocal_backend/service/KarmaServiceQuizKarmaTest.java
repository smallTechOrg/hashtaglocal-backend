package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.KarmaTransactionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionStatus;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionType;
import org.smalltech.hashtaglocal_backend.repository.KarmaTransactionRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;

/** Quiz karma is earned straight away, and at most once per user per day. */
@ExtendWith(MockitoExtension.class)
class KarmaServiceQuizKarmaTest {

  @Mock private KarmaTransactionRepository karmaTransactionRepository;
  @Mock private UserRepository userRepository;
  @InjectMocks private KarmaService service;

  private UserEntity user() {
    UserEntity user = new UserEntity();
    user.setId(7L);
    return user;
  }

  @Test
  void firstCorrectAnswerOfTheDayCreditsEarnedKarma() {
    UserEntity user = user();
    when(karmaTransactionRepository.existsByUserEntityIdAndTypeAndCreatedAtAfter(
            eq(7L), eq(KarmaTransactionType.QUIZ_CORRECT), any()))
        .thenReturn(false);

    int awarded = service.tryAwardQuizKarma(user);

    assertEquals(5, awarded);
    assertEquals(5, user.getKarmaEarned());
    // One atomic increment, not a read-modify-write of the entity.
    verify(userRepository).addKarma(7L, 5, 0);
    ArgumentCaptor<KarmaTransactionEntity> saved =
        ArgumentCaptor.forClass(KarmaTransactionEntity.class);
    verify(karmaTransactionRepository).save(saved.capture());
    assertEquals(KarmaTransactionType.QUIZ_CORRECT, saved.getValue().getType());
    assertEquals(KarmaTransactionStatus.EARNED, saved.getValue().getStatus());
  }

  @Test
  void aSecondCorrectAnswerTheSameDayAwardsNothing() {
    UserEntity user = user();
    when(karmaTransactionRepository.existsByUserEntityIdAndTypeAndCreatedAtAfter(
            eq(7L), eq(KarmaTransactionType.QUIZ_CORRECT), any()))
        .thenReturn(true);

    int awarded = service.tryAwardQuizKarma(user);

    assertEquals(0, awarded);
    assertEquals(0, user.getKarmaEarned());
    verify(karmaTransactionRepository, never()).save(any());
    verify(userRepository, never()).addKarma(any(), anyInt(), anyInt());
  }
}
