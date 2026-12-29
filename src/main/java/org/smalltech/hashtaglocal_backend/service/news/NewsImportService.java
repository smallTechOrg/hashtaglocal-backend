package org.smalltech.hashtaglocal_backend.service.news;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.smalltech.hashtaglocal_backend.config.TimeConstants;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSettingsEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSettingsRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSourceRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsStoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns one page into one {@code news_stories} row: judged by {@link NewsFilter}, checked by {@link
 * NewsChecks}, and compared with the stories we already have.
 */
@Service
class NewsImportService {

  /** How long a story with no known end stays public. */
  static final int DAYS_WITHOUT_END = 7;

  private static final int CORRECTIONS = 12;

  private final NewsFilter filter;
  private final NewsStoryRepository stories;
  private final NewsSourceRepository sources;
  private final LocalityRepository localities;
  private final NewsLocalityRepository newsLocalities;
  private final NewsSettingsRepository settings;
  private final TransactionTemplate transaction;
  private final EntityManager entityManager;
  private final Clock clock;

  @Autowired
  NewsImportService(
      NewsFilter filter,
      NewsStoryRepository stories,
      NewsSourceRepository sources,
      LocalityRepository localities,
      NewsLocalityRepository newsLocalities,
      NewsSettingsRepository settings,
      TransactionTemplate transaction,
      EntityManager entityManager) {
    this(
        filter,
        stories,
        sources,
        localities,
        newsLocalities,
        settings,
        transaction,
        entityManager,
        Clock.system(TimeConstants.APP_ZONE));
  }

  NewsImportService(
      NewsFilter filter,
      NewsStoryRepository stories,
      NewsSourceRepository sources,
      LocalityRepository localities,
      NewsLocalityRepository newsLocalities,
      NewsSettingsRepository settings,
      TransactionTemplate transaction,
      EntityManager entityManager,
      Clock clock) {
    this.filter = filter;
    this.stories = stories;
    this.sources = sources;
    this.localities = localities;
    this.newsLocalities = newsLocalities;
    this.settings = settings;
    this.transaction = transaction;
    this.entityManager = entityManager;
    this.clock = clock;
  }

  /**
   * Whether the page still has to be read: it was never read, or it was dropped on a short extract
   * and now has its full text.
   */
  boolean isNew(NewsLocalityEntity locality, NewsPage page) {
    return !stories.existsByLocalityIdAndUrl(locality.getId(), page.url())
        || (page.fullText()
            && stories.existsByLocalityIdAndUrlAndStatusAndChecks(
                locality.getId(), page.url(), NewsStatus.DROPPED, NewsChecks.EXTRACT_ONLY));
  }

  /**
   * Judges the page and stores the result.
   *
   * @throws RuntimeException when the AI fails; nothing is stored, so the next run tries again
   */
  NewsStoryEntity importPage(NewsLocalityEntity locality, NewsPage page) {
    // A run started from Ops is one web request, which would otherwise keep showing the stories as
    // they were when it began, without what Ops approved, edited or rejected meanwhile.
    entityManager.clear();
    LocalDate today = LocalDate.now(clock);
    NewsSourceEntity source = source(page.url());
    List<NewsStoryEntity> current =
        stories.findCurrent(locality.getId(), locality.hashtag(), today);
    NewsJudgement answer =
        filter.judge(
            page,
            source,
            new NewsFilter.Context(
                locality,
                settings.findById(NewsSettingsEntity.ONLY_ROW).orElseThrow().getBrief(),
                today,
                current,
                corrections()));
    NewsStoryEntity same =
        current.stream().filter(s -> s.getId().equals(answer.sameAs())).findFirst().orElse(null);
    boolean newFacts = answer.newFacts() && !isOlder(page, same);
    boolean updates = same != null && newFacts && same.getStatus() != NewsStatus.REJECTED;
    NewsChecks.Result result =
        NewsChecks.check(
            answer,
            page,
            source,
            locality.hashtag(),
            hashtag -> localities.findByHashtagFlexible(hashtag).isPresent(),
            newsLocalities::isEnabled,
            updates ? same : null,
            today);
    NewsStoryEntity story = story(locality, page, source, answer, result, today);
    link(story, same, newFacts);
    return transaction.execute(
        status -> {
          stories.deletePage(
              locality.getId(), page.url(), NewsStatus.DROPPED, NewsChecks.EXTRACT_ONLY);
          return stories.save(story);
        });
  }

  /**
   * Pages are not read in the order they were published. What an older page says differently is not
   * news about the story: it is what was known before.
   */
  private static boolean isOlder(NewsPage page, NewsStoryEntity story) {
    return story != null
        && page.publishedOn() != null
        && story.getPublishedOn() != null
        && page.publishedOn().isBefore(story.getPublishedOn());
  }

  /** Where Ops disagreed with the filter. That a story is over by now is no disagreement. */
  private List<NewsStoryEntity> corrections() {
    return stories.findCorrections(Limit.of(CORRECTIONS * 3)).stream()
        .filter(s -> !s.getHeadline().isBlank())
        .filter(s -> !NewsService.isTakenDown(s))
        .filter(
            s ->
                !LocalDate.ofInstant(s.getReviewedAt(), TimeConstants.APP_ZONE)
                    .isAfter(s.getShowUntil()))
        .limit(CORRECTIONS)
        .toList();
  }

  private NewsSourceEntity source(String url) {
    String key = NewsLinks.sourceKey(url);
    return sources
        .findByKey(key)
        .orElseGet(
            () ->
                sources.save(
                    NewsSourceEntity.builder().key(key).name(NewsLinks.sourceName(key)).build()));
  }

  private NewsStoryEntity story(
      NewsLocalityEntity locality,
      NewsPage page,
      NewsSourceEntity source,
      NewsJudgement answer,
      NewsChecks.Result result,
      LocalDate today) {
    String title = page.title().isBlank() ? page.url() : page.title();
    // That a current story is over is itself news for a few days.
    boolean saysItIsOver =
        result.verdict() != NewsVerdict.DROP
            && answer.endsOn() != null
            && answer.endsOn().isBefore(today);
    return NewsStoryEntity.builder()
        .localityId(locality.getId())
        .source(source)
        .url(page.url())
        .sourceTitle(cut(title, 500))
        .publishedOn(page.publishedOn())
        .hashtag(result.hashtag())
        .category(answer.category())
        .headline(answer.headline() == null ? "" : cut(answer.headline(), 160))
        .summary(answer.summary() == null ? "" : cut(answer.summary(), 500))
        .place(cut(answer.place(), 200))
        .startsOn(answer.startsOn())
        .endsOn(answer.endsOn())
        .showUntil(showUntil(answer.startsOn(), saysItIsOver ? null : answer.endsOn(), today))
        .verdict(result.verdict())
        .reason(cut(result.reason(), 500))
        .checks(result.failed().isEmpty() ? null : String.join("\n", result.failed()))
        .proof(answer.proof().isEmpty() ? null : String.join("\n", answer.proof()))
        .judgedBy(cut(answer.judgedBy(), 100))
        .createdAt(clock.instant())
        .build();
  }

  /** The last day, or a week from the start (or from today) when the end is not known. */
  static LocalDate showUntil(LocalDate startsOn, LocalDate endsOn, LocalDate today) {
    if (endsOn != null) {
      return endsOn;
    }
    LocalDate from = startsOn != null && startsOn.isAfter(today) ? startsOn : today;
    return from.plusDays(DAYS_WITHOUT_END);
  }

  /** Sets the status, and ties the page to {@code same}, the current story it is about. */
  private static void link(NewsStoryEntity story, NewsStoryEntity same, boolean newFacts) {
    if (story.getVerdict() == NewsVerdict.DROP) {
      story.setStatus(NewsStatus.DROPPED);
      return;
    }
    if (same != null && !newFacts) {
      story.setStatus(NewsStatus.DUPLICATE);
      story.setDuplicateOfId(same.getId());
      return;
    }
    // An update changes nothing about the older version until Ops approves it.
    story.setStatus(NewsStatus.PENDING);
    if (same != null) {
      story.setReplacesId(same.getId());
      if (same.getStatus() == NewsStatus.REJECTED) {
        String note = same.getReviewNote() == null ? "" : ": " + same.getReviewNote();
        String check = "Ops rejected an earlier version (story " + same.getId() + ")" + note;
        story.setChecks(story.getChecks() == null ? check : story.getChecks() + "\n" + check);
      }
    }
  }

  /** Public stories to search again, because something about them may have changed. */
  List<NewsStoryEntity> dueForFollowUp(NewsLocalityEntity locality, Instant before, int limit) {
    return stories.findDueForFollowUp(
        locality.getId(), LocalDate.now(clock), before, Limit.of(limit));
  }

  void followedUp(NewsStoryEntity story) {
    stories.markFollowedUp(story.getId(), clock.instant());
  }

  private static String cut(String text, int max) {
    return text == null || text.length() <= max ? text : text.substring(0, max - 1) + "…";
  }
}
