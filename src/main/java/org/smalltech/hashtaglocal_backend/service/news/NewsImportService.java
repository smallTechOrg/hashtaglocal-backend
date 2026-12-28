package org.smalltech.hashtaglocal_backend.service.news;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.smalltech.hashtaglocal_backend.config.TimeConstants;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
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
  private final TransactionTemplate transaction;
  private final Clock clock;

  @Autowired
  NewsImportService(
      NewsFilter filter,
      NewsStoryRepository stories,
      NewsSourceRepository sources,
      LocalityRepository localities,
      TransactionTemplate transaction) {
    this(filter, stories, sources, localities, transaction, Clock.system(TimeConstants.APP_ZONE));
  }

  NewsImportService(
      NewsFilter filter,
      NewsStoryRepository stories,
      NewsSourceRepository sources,
      LocalityRepository localities,
      TransactionTemplate transaction,
      Clock clock) {
    this.filter = filter;
    this.stories = stories;
    this.sources = sources;
    this.localities = localities;
    this.transaction = transaction;
    this.clock = clock;
  }

  boolean isNew(NewsChannelEntity channel, NewsPage page) {
    return !stories.existsByChannelIdAndUrl(channel.getId(), page.url());
  }

  /**
   * Judges the page and stores the result.
   *
   * @throws RuntimeException when the AI fails; nothing is stored, so the next run tries again
   */
  NewsStoryEntity importPage(NewsChannelEntity channel, NewsPage page) {
    LocalDate today = LocalDate.now(clock);
    NewsSourceEntity source = source(page.url());
    List<NewsStoryEntity> current = stories.findCurrent(channel.getId(), today);
    NewsJudgement answer =
        filter.judge(
            page,
            source,
            new NewsFilter.Context(
                channel.getHashtag(),
                channel.getBrief(),
                today,
                current,
                stories.findCorrections(channel.getId(), Limit.of(CORRECTIONS))));
    NewsChecks.Result result =
        NewsChecks.check(
            answer,
            page,
            source,
            channel.getHashtag(),
            hashtag -> localities.findByHashtagFlexible(hashtag).isPresent(),
            today);
    Optional<NewsStoryEntity> same =
        current.stream().filter(s -> s.getId().equals(answer.sameAs())).findFirst();
    return transaction.execute(
        status -> save(story(channel, page, source, answer, result, today), answer, same));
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
      NewsChannelEntity channel,
      NewsPage page,
      NewsSourceEntity source,
      NewsJudgement answer,
      NewsChecks.Result result,
      LocalDate today) {
    String title = page.title().isBlank() ? page.url() : page.title();
    return NewsStoryEntity.builder()
        .channelId(channel.getId())
        .source(source)
        .url(page.url())
        .sourceTitle(cut(title, 500))
        .publishedOn(page.publishedOn())
        .hashtag(result.hashtag())
        .category(answer.category())
        .headline(cut(answer.headline() == null ? title : answer.headline(), 160))
        .summary(cut(answer.summary() == null ? result.reason() : answer.summary(), 500))
        .place(cut(answer.place(), 200))
        .startsOn(answer.startsOn())
        .endsOn(answer.endsOn())
        .showUntil(showUntil(answer.startsOn(), answer.endsOn(), today))
        .verdict(result.verdict())
        .reason(cut(result.reason(), 500))
        .checks(result.failed().isEmpty() ? null : String.join("\n", result.failed()))
        .proof(answer.proof().isEmpty() ? null : String.join("\n", answer.proof()))
        .judgedBy(cut(answer.judgedBy(), 100))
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

  private NewsStoryEntity save(
      NewsStoryEntity story, NewsJudgement answer, Optional<NewsStoryEntity> same) {
    if (story.getVerdict() == NewsVerdict.DROP) {
      story.setStatus(NewsStatus.DROPPED);
      return stories.save(story);
    }
    if (same.isPresent() && !answer.newFacts()) {
      story.setStatus(NewsStatus.DUPLICATE);
      story.setDuplicateOfId(same.get().getId());
      return stories.save(story);
    }
    story.setStatus(NewsStatus.PENDING);
    same.ifPresent(old -> linkUpdate(story, old));
    return stories.save(story);
  }

  /** {@code story} has news about {@code old}. */
  private void linkUpdate(NewsStoryEntity story, NewsStoryEntity old) {
    switch (old.getStatus()) {
      case APPROVED -> story.setReplacesId(old.getId());
      case PENDING -> {
        // An uncertain page may not push out a story: then Ops sees both.
        if (story.getVerdict() == NewsVerdict.KEEP) {
          // Nobody approved the old version, so the newer one takes its place now, unless Ops
          // approved it while this page was being read.
          boolean replaced = stories.markReplaced(old.getId(), NewsStatus.PENDING) > 0;
          story.setReplacesId(replaced ? old.getReplacesId() : old.getId());
        }
      }
      default -> {
        String note = old.getReviewNote() == null ? "" : ": " + old.getReviewNote();
        String check = "Ops rejected an earlier version (story " + old.getId() + ")" + note;
        story.setChecks(story.getChecks() == null ? check : story.getChecks() + "\n" + check);
      }
    }
  }

  /** Public stories to search again, because something about them may have changed. */
  List<NewsStoryEntity> dueForFollowUp(NewsChannelEntity channel, Instant before, int limit) {
    return stories.findDueForFollowUp(
        channel.getId(), LocalDate.now(clock), before, Limit.of(limit));
  }

  void followedUp(NewsStoryEntity story) {
    stories.markFollowedUp(story.getId(), clock.instant());
  }

  private static String cut(String text, int max) {
    return text == null || text.length() <= max ? text : text.substring(0, max - 1) + "…";
  }
}
