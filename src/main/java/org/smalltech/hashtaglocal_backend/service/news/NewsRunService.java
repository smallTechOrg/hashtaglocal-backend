package org.smalltech.hashtaglocal_backend.service.news;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.smalltech.hashtaglocal_backend.config.TimeConstants;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.repository.NewsChannelRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSearchRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.news.NewsSearchClient.SearchException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * One news run: for every enabled channel, search the web, read the new pages one by one and store
 * what the filter says. Pages are read in order, so a page can be recognised as the same story as
 * one read a moment ago.
 */
@Service
@Slf4j
public class NewsRunService {

  /**
   * The searches return the last week at most; a page that says it is older than this is not read.
   */
  static final int MAX_AGE_DAYS = 14;

  // A first run finds about 130 pages, a daily one far fewer. A page takes about 7 seconds.
  static final int MAX_PAGES = 120;
  static final int MAX_FOLLOW_UPS = 5;
  private static final Duration FOLLOW_UP_EVERY = Duration.ofDays(3);
  // Cloud Scheduler and Cloud Run stop a job after 30 minutes.
  private static final Duration TIME_LIMIT = Duration.ofMinutes(20);
  private static final int MAX_FAILURES_IN_A_ROW = 5;
  // After a rate limit or a short outage; longer after each failure, about three minutes in all.
  private static final Duration RETRY_WAIT = Duration.ofSeconds(20);

  private final NewsChannelRepository channels;
  private final NewsSearchRepository searches;
  private final NewsSearchClient searchClient;
  private final NewsImportService importService;
  private final NewsFilter filter;
  private final Clock clock;
  private final Duration retryWait;

  @Autowired
  NewsRunService(
      NewsChannelRepository channels,
      NewsSearchRepository searches,
      NewsSearchClient searchClient,
      NewsImportService importService,
      NewsFilter filter) {
    this(
        channels,
        searches,
        searchClient,
        importService,
        filter,
        Clock.system(TimeConstants.APP_ZONE),
        RETRY_WAIT);
  }

  NewsRunService(
      NewsChannelRepository channels,
      NewsSearchRepository searches,
      NewsSearchClient searchClient,
      NewsImportService importService,
      NewsFilter filter,
      Clock clock,
      Duration retryWait) {
    this.channels = channels;
    this.searches = searches;
    this.searchClient = searchClient;
    this.importService = importService;
    this.filter = filter;
    this.clock = clock;
    this.retryWait = retryWait;
  }

  /**
   * Runs every enabled channel. A channel that fails is recorded and the next one still runs.
   *
   * @return false when a channel got nothing done, so someone has to look
   */
  public boolean run() {
    if (!filter.isConfigured()) {
      log.warn("[NEWS] Skipped: ROUTER0_API_KEY is not set, so there is no search and no AI");
      return true;
    }
    Instant deadline = clock.instant().plus(TIME_LIMIT);
    boolean allWorked = true;
    for (NewsChannelEntity channel : channels.findNextToRun()) {
      if (!clock.instant().isBefore(deadline)) {
        log.warn("[NEWS] No time left for {}; it comes first next time", channel.getHashtag());
        break;
      }
      try {
        allWorked &= run(channel, deadline);
      } catch (RuntimeException e) {
        log.error("[NEWS] {} failed", channel.getHashtag(), e);
        record(channel, NewsChannelEntity.STATUS_ERROR, "The run stopped: " + e.getMessage(), 0);
        allWorked = false;
      }
    }
    return allWorked;
  }

  /** False when nothing worked. */
  private boolean run(NewsChannelEntity channel, Instant deadline) {
    Found found = findNewPages(channel, deadline);
    List<String> notes = new ArrayList<>();
    if (found.failedSearches() > 0) {
      notes.add(found.failedSearches() + " searches failed: " + found.firstError());
    }

    // A page that fails gets a second try at the end: a page found by a last-day search may not be
    // found again tomorrow.
    Deque<NewsPage> queue = new ArrayDeque<>(found.pages());
    Set<String> unread = new HashSet<>();
    int calls = 0;
    int read = 0;
    int added = 0;
    int failedInARow = 0;
    while (!queue.isEmpty() && calls < MAX_PAGES && clock.instant().isBefore(deadline)) {
      NewsPage page = queue.poll();
      calls++;
      try {
        NewsStoryEntity story = importService.importPage(channel, page);
        read++;
        unread.remove(page.url());
        failedInARow = 0;
        if (story.getStatus() == NewsStatus.PENDING) {
          added++;
        }
        log.info("[NEWS] {} {} {}", channel.getHashtag(), story.getStatus(), page.url());
      } catch (RuntimeException e) {
        failedInARow++;
        if (unread.add(page.url())) {
          queue.add(page);
        }
        log.warn("[NEWS] Could not read {}: {}", page.url(), e.getMessage());
        if (needsFixing(e) || failedInARow == MAX_FAILURES_IN_A_ROW) {
          notes.add("Stopped early: " + e.getMessage());
          break;
        }
        if (e instanceof AiProviderException ai && ai.isTemporary()) {
          pause(retryWait.multipliedBy(failedInARow));
        }
      }
    }
    int left = found.pages().size() - read - unread.size();
    if (left > 0) {
      notes.add(left + " pages left for the next run");
    }
    if (!unread.isEmpty()) {
      notes.add(unread.size() + " pages could not be read; the next run tries them again");
    }

    boolean nothingWorked = found.allSearchesFailed() || (read == 0 && !found.pages().isEmpty());
    String status =
        nothingWorked
            ? NewsChannelEntity.STATUS_ERROR
            : notes.isEmpty() ? NewsChannelEntity.STATUS_OK : NewsChannelEntity.STATUS_PARTIAL;
    notes.addFirst(
        "%d new pages, %d read, %d for review".formatted(found.pages().size(), read, added));
    record(channel, status, String.join(". ", notes), added);
    return !nothingWorked;
  }

  private static void pause(Duration time) {
    try {
      Thread.sleep(time);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("The server is shutting down", e);
    }
  }

  /** True for a problem that every page will have, such as a rejected key or used-up credit. */
  private static boolean needsFixing(RuntimeException e) {
    return e instanceof AiProviderException ai
        && !ai.isTemporary()
        && ai.getFailure() != AiFailure.BAD_REQUEST;
  }

  /** What the searches found: pages not read before, the best result of every search first. */
  private record Found(List<NewsPage> pages, int searches, int failedSearches, String firstError) {
    boolean allSearchesFailed() {
      return searches > 0 && failedSearches == searches;
    }
  }

  private Found findNewPages(NewsChannelEntity channel, Instant deadline) {
    List<List<NewsPage>> results = new ArrayList<>();
    int failed = 0;
    String firstError = null;

    List<NewsSearchEntity> channelSearches =
        searches.findAllByChannelIdAndEnabledTrueOrderByIdAsc(channel.getId());
    for (NewsSearchEntity search : channelSearches) {
      try {
        checkTime(deadline);
        List<NewsPage> pages =
            searchClient.search(
                search.getQuery(), channel.getCountry(), search.siteList(), search.getPeriod());
        results.add(pages);
        searches.recordRun(search.getId(), clock.instant(), pages.size(), null);
      } catch (SearchException e) {
        failed++;
        firstError = firstError == null ? e.getMessage() : firstError;
        searches.recordRun(search.getId(), clock.instant(), null, e.getMessage());
        log.warn("[NEWS] Search \"{}\" failed: {}", search.getQuery(), e.getMessage());
      }
    }

    List<NewsStoryEntity> followUps =
        importService.dueForFollowUp(
            channel, clock.instant().minus(FOLLOW_UP_EVERY), MAX_FOLLOW_UPS);
    for (NewsStoryEntity story : followUps) {
      try {
        checkTime(deadline);
        results.add(
            searchClient.search(
                story.getHeadline(), channel.getCountry(), List.of(), NewsPeriod.WEEK));
        importService.followedUp(story);
      } catch (SearchException e) {
        failed++;
        firstError = firstError == null ? e.getMessage() : firstError;
      }
    }

    LocalDate oldest = LocalDate.now(clock).minusDays(MAX_AGE_DAYS);
    Map<String, NewsPage> pages = new LinkedHashMap<>();
    for (int rank = 0; rank < NewsSearchClient.SITE_RESULTS; rank++) {
      for (List<NewsPage> result : results) {
        if (rank < result.size()) {
          NewsPage page = result.get(rank);
          boolean old = page.publishedOn() != null && page.publishedOn().isBefore(oldest);
          if (!old && !pages.containsKey(page.url()) && importService.isNew(channel, page)) {
            pages.put(page.url(), page);
          }
        }
      }
    }
    return new Found(
        List.copyOf(pages.values()), channelSearches.size() + followUps.size(), failed, firstError);
  }

  /** When router0 hangs, a search takes three minutes to fail. The first error names the cause. */
  private void checkTime(Instant deadline) {
    if (!clock.instant().isBefore(deadline)) {
      throw new SearchException("no time left");
    }
  }

  private void record(NewsChannelEntity channel, String status, String note, int added) {
    log.info("[NEWS] {} finished, {}: {}", channel.getHashtag(), status, note);
    channels.recordRun(channel.getId(), clock.instant(), status, note, added);
  }
}
