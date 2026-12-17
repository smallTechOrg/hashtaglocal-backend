package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.mapper.BulletinViewMapper;
import org.smalltech.hashtaglocal_backend.model.KarmaPointsConfig;
import org.smalltech.hashtaglocal_backend.model.KarmaTransactionType;
import org.smalltech.hashtaglocal_backend.model.response.QuizAttemptResultData;
import org.smalltech.hashtaglocal_backend.repository.BulletinRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizAttemptRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;

/** A correct quiz answer is credited as earned karma; a wrong answer or a timeout is not. */
@ExtendWith(MockitoExtension.class)
class BulletinServiceQuizKarmaTest {

  private static final long USER_ID = 7L;
  private static final long QUIZ_ID = 11L;

  @Mock private BulletinRepository bulletinRepository;
  @Mock private LocalityRepository localityRepository;
  @Mock private QuizRepository quizRepository;
  @Mock private QuizAttemptRepository quizAttemptRepository;
  @Mock private BulletinViewMapper bulletinViewMapper;
  @Mock private UserRepository userRepository;
  @Mock private KarmaService karmaService;
  @InjectMocks private BulletinService service;

  private QuizEntity quizWithAnswer(int answer) {
    QuizEntity quiz = new QuizEntity();
    quiz.setAnswerOptionIndex(answer);
    when(quizRepository.findById(QUIZ_ID)).thenReturn(Optional.of(quiz));
    when(quizAttemptRepository.findByUserIdAndQuizId(USER_ID, QUIZ_ID))
        .thenReturn(Optional.empty());
    return quiz;
  }

  @Test
  void correctAnswerAwardsEarnedQuizKarma() {
    quizWithAnswer(2);
    UserEntity user = new UserEntity();
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(karmaService.awardEarnedKarma(user, KarmaTransactionType.QUIZ_CORRECT))
        .thenReturn(KarmaPointsConfig.QUIZ_CORRECT);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 2);

    assertEquals(true, result.getIsCorrect());
    assertEquals(5, result.getKarmaAwarded());
    verify(karmaService).awardEarnedKarma(user, KarmaTransactionType.QUIZ_CORRECT);
  }

  @Test
  void wrongAnswerAwardsNothing() {
    quizWithAnswer(2);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 3);

    assertEquals(false, result.getIsCorrect());
    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).awardEarnedKarma(any(), eq(KarmaTransactionType.QUIZ_CORRECT));
  }

  @Test
  void timeoutAwardsNothing() {
    quizWithAnswer(2);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, null);

    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).awardEarnedKarma(any(), any());
  }
}
