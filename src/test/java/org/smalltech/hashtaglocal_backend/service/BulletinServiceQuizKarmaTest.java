package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.entity.BulletinEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.QuizEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.mapper.BulletinViewMapper;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;
import org.smalltech.hashtaglocal_backend.model.response.QuizAttemptResultData;
import org.smalltech.hashtaglocal_backend.repository.BulletinRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizAttemptRepository;
import org.smalltech.hashtaglocal_backend.repository.QuizRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;

/**
 * A correct answer to today's published quiz earns quiz karma (once a day, decided by
 * KarmaService); a wrong answer, a timeout, or any other quiz (old, other city's, unpublished)
 * earns none. The attempt is recorded and the answer revealed either way.
 */
@ExtendWith(MockitoExtension.class)
class BulletinServiceQuizKarmaTest {

  private static final long USER_ID = 7L;
  private static final long QUIZ_ID = 11L;
  private static final long LOCALITY_ID = 3L;

  @Mock private BulletinRepository bulletinRepository;
  @Mock private LocalityRepository localityRepository;
  @Mock private QuizRepository quizRepository;
  @Mock private QuizAttemptRepository quizAttemptRepository;
  @Mock private BulletinViewMapper bulletinViewMapper;
  @Mock private UserRepository userRepository;
  @Mock private KarmaService karmaService;
  @InjectMocks private BulletinService service;

  private QuizEntity quiz(int answer, QuizStatus status) {
    QuizEntity quiz = new QuizEntity();
    quiz.setId(QUIZ_ID);
    quiz.setLocality(Locality.builder().id(LOCALITY_ID).build());
    quiz.setAnswerOptionIndex(answer);
    quiz.setStatus(status);
    when(quizRepository.findById(QUIZ_ID)).thenReturn(Optional.of(quiz));
    when(quizAttemptRepository.findByUserIdAndQuizId(USER_ID, QUIZ_ID))
        .thenReturn(Optional.empty());
    return quiz;
  }

  /** Today's bulletin for the quiz's locality links the given quiz (or none). */
  private void todaysBulletinLinks(QuizEntity linked) {
    BulletinEntity bulletin = new BulletinEntity();
    bulletin.setQuiz(linked);
    when(bulletinRepository.findByLocalityIdAndDate(LOCALITY_ID, LocalDate.now()))
        .thenReturn(Optional.of(bulletin));
  }

  private UserEntity lockedUser() {
    UserEntity user = new UserEntity();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    return user;
  }

  @Test
  void correctAnswerToTodaysQuizAwardsWhatKarmaServiceGrants() {
    QuizEntity quiz = quiz(2, QuizStatus.PUBLISHED);
    todaysBulletinLinks(quiz);
    UserEntity user = lockedUser();
    when(karmaService.tryAwardQuizKarma(user)).thenReturn(5);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 2);

    assertEquals(true, result.getIsCorrect());
    assertEquals(5, result.getKarmaAwarded());
  }

  @Test
  void secondCorrectAnswerTheSameDayEarnsNothingButStaysCorrect() {
    QuizEntity quiz = quiz(2, QuizStatus.PUBLISHED);
    todaysBulletinLinks(quiz);
    UserEntity user = lockedUser();
    when(karmaService.tryAwardQuizKarma(user)).thenReturn(0);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 2);

    assertEquals(true, result.getIsCorrect());
    assertEquals(0, result.getKarmaAwarded());
  }

  @Test
  void correctAnswerToAQuizThatIsNotTodaysEarnsNothing() {
    quiz(2, QuizStatus.PUBLISHED);
    QuizEntity other = new QuizEntity();
    other.setId(99L);
    todaysBulletinLinks(other);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 2);

    assertEquals(true, result.getIsCorrect());
    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).tryAwardQuizKarma(any());
  }

  @Test
  void correctAnswerWhenTheCityHasNoBulletinTodayEarnsNothing() {
    quiz(2, QuizStatus.PUBLISHED);
    when(bulletinRepository.findByLocalityIdAndDate(LOCALITY_ID, LocalDate.now()))
        .thenReturn(Optional.empty());

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 2);

    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).tryAwardQuizKarma(any());
  }

  @Test
  void correctAnswerToAnUnpublishedQuizEarnsNothing() {
    quiz(2, QuizStatus.PENDING);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 2);

    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).tryAwardQuizKarma(any());
  }

  @Test
  void wrongAnswerAwardsNothing() {
    quiz(2, QuizStatus.PUBLISHED);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, 3);

    assertEquals(false, result.getIsCorrect());
    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).tryAwardQuizKarma(any());
  }

  @Test
  void timeoutAwardsNothing() {
    quiz(2, QuizStatus.PUBLISHED);

    QuizAttemptResultData result = service.submitAttempt(USER_ID, QUIZ_ID, null);

    assertEquals(0, result.getKarmaAwarded());
    verify(karmaService, never()).tryAwardQuizKarma(any());
  }
}
