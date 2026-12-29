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
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSearchRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.news.NewsSearchClient.SearchException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * One news run: for every locality whose turn it is, search the web, read the new pages one by one
 * and store what the filter says. Pages are read in order, so a page can be recognised as the same
 * story as one read a moment ago.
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
  // Cloud Scheduler and Cloud Run stop a job after 30 minutes. No locality is started late in a
  // run: its searches would be paid for without time to read what they find.
  private static final Duration TIME_LIMIT = Duration.ofMinutes(25);
  private static final Duration START_LIMIT = Duration.ofMinutes(10);
  private static final int MAX_FAILURES_IN_A_ROW = 5;
  // Each try pays for all searches again, so three a morning are enough.
  private static final Duration TRY_AGAIN_AFTER = Duration.ofHours(2);
  private static final int AI_TRIES = 3;
  // After a rate limit or a short outage; longer after each failure, about three minutes in all.
  private static final Duration RETRY_WAIT = Duration.ofSeconds(20);

  private final NewsLocalityRepository localities;
  private final NewsSearchRepository searches;
  private final NewsSearchClient searchClient;
  private final NewsImportService importService;
  private final NewsFilter filter;
  private final Clock clock;
  private final Duration retryWait;

  @Autowired
  NewsRunService(
      NewsLocalityRepository localities,
      NewsSearchRepository searches,
      NewsSearchClient searchClient,
      NewsImportService importService,
      NewsFilter filter) {
    this(
        localities,
        searches,
        searchClient,
        importService,
        filter,
        Clock.system(TimeConstants.APP_ZONE),
        RETRY_WAIT);
  }

  NewsRunService(
      NewsLocalityRepository localities,
      NewsSearchRepository searches,
      NewsSearchClient searchClient,
      NewsImportService importService,
      NewsFilter filter,
      Clock clock,
      Duration retryWait) {
    this.localities = localities;
    this.searches = searches;
    this.searchClient = searchClient;
    this.importService = importService;
    this.filter = filter;
    this.clock = clock;
    this.retryWait = retryWait;
  }

  /**
   * Runs the localities that did not run today, the one that waits longest first, until the time is
   * up. The scheduler calls this often enough for all to get their turn.
   *
   * @return false when the search or the AI stopped working, so someone has to look
   */
  public boolean run() {
    Instant today = LocalDate.now(clock).atStartOfDay(clock.getZone()).toInstant();
    return run(localities.findDue(today, clock.instant().minus(TRY_AGAIN_AFTER)));
  }

  /** Runs one locality now, also when it ran today or is turned off. */
  public boolean run(Long localityId) {
    return run(
        List.of(
            localities
                .findWithLocality(localityId)
                .orElseThrow(
                    () ->
                        new NewsException(
                            HttpStatus.NOT_FOUND, "Locality not found: " + localityId))));
  }

  private boolean run(List<NewsLocalityEntity> due) {
    if (due.isEmpty()) {
      return true;
    }
    String problem = aiProblem();
    if (problem != null) {
      // Found out before any search is paid for: the scheduler calls again and again all morning.
      String note = "Nothing was searched, because the AI does not work: " + problem;
      record(due.getFirst(), NewsLocalityEntity.STATUS_ERROR, note, 0);
      return false;
    }
    Instant start = clock.instant();
    boolean allWorked = true;
    int done = 0;
    for (NewsLocalityEntity locality : due) {
      if (!clock.instant().isBefore(start.plus(START_LIMIT))) {
        log.info("[NEWS] {} localities are left for the next call", due.size() - done);
        break;
      }
      done++;
      try {
        if (!run(locality, start.plus(TIME_LIMIT))) {
          return false; // the others would only spend searches
        }
      } catch (RuntimeException e) {
        log.error("[NEWS] {} failed", locality.hashtag(), e);
        record(locality, NewsLocalityEntity.STATUS_ERROR, "The run stopped: " + e.getMessage(), 0);
        allWorked = false;
      }
    }
    return allWorked;
  }

  /** Why the AI does not work, or null. A short outage or a rate limit gets time to pass. */
  private String aiProblem() {
    String problem = filter.problem();
    for (int tries = 1; problem != null && tries < AI_TRIES; tries++) {
      pause(retryWait.multipliedBy(tries));
      problem = filter.problem();
    }
    return problem;
  }

  /** False when the search or the AI stopped working, which hits every other locality too. */
  private boolean run(NewsLocalityEntity locality, Instant deadline) {
    NewsCoverage coverage = importService.coverage(locality);
    Found found = findNewPages(coverage, deadline);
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
    boolean gaveUp = false;
    while (!queue.isEmpty() && calls < MAX_PAGES && clock.instant().isBefore(deadline)) {
      NewsPage page = queue.poll();
      calls++;
      try {
        NewsStoryEntity story = importService.importPage(coverage, page);
        read++;
        unread.remove(page.url());
        failedInARow = 0;
        if (story.getStatus() == NewsStatus.PENDING) {
          added++;
        }
        log.info("[NEWS] {} {} {}", locality.hashtag(), story.getStatus(), page.url());
      } catch (RuntimeException e) {
        failedInARow++;
        if (unread.add(page.url())) {
          queue.add(page);
        }
        log.warn("[NEWS] Could not read {}: {}", page.url(), e.getMessage());
        if (needsFixing(e) || failedInARow == MAX_FAILURES_IN_A_ROW) {
          notes.add("Stopped early: " + e.getMessage());
          gaveUp = true;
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

    // An error is tried again the same day: what a last-day search found may be gone tomorrow.
    boolean stopped = found.allSearchesFailed() || gaveUp || (read == 0 && left > 0);
    String status =
        stopped
            ? NewsLocalityEntity.STATUS_ERROR
            : notes.isEmpty() ? NewsLocalityEntity.STATUS_OK : NewsLocalityEntity.STATUS_PARTIAL;
    notes.addFirst(
        "%d new pages, %d read, %d for review".formatted(found.pages().size(), read, added));
    record(locality, status, String.join(". ", notes), added);
    return !stopped;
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

  private Found findNewPages(NewsCoverage coverage, Instant deadline) {
    NewsLocalityEntity locality = coverage.locality();
    List<List<NewsPage>> results = new ArrayList<>();
    int failed = 0;
    String firstError = null;

    List<NewsSearchEntity> all = searches.findAllByEnabledTrueOrderByIdAsc();
    for (NewsSearchEntity search : all) {
      try {
        checkTime(deadline);
        List<NewsPage> pages =
            searchClient.search(search.queryFor(locality), search.siteList(), search.getPeriod());
        results.add(pages);
        searches.recordRun(search.getId(), clock.instant(), pages.size(), null);
      } catch (SearchException e) {
        failed++;
        firstError = firstError == null ? e.getMessage() : firstError;
        searches.recordRun(search.getId(), clock.instant(), null, e.getMessage());
        log.warn("[NEWS] Search \"{}\" failed: {}", search.queryFor(locality), e.getMessage());
      }
    }

    List<NewsStoryEntity> followUps =
        importService.dueForFollowUp(
            coverage, clock.instant().minus(FOLLOW_UP_EVERY), MAX_FOLLOW_UPS);
    for (NewsStoryEntity story : followUps) {
      try {
        checkTime(deadline);
        results.add(searchClient.search(story.getHeadline(), List.of(), NewsPeriod.WEEK));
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
          if (!old && !pages.containsKey(page.url()) && importService.isNew(coverage, page)) {
            pages.put(page.url(), page);
          }
        }
      }
    }
    return new Found(
        List.copyOf(pages.values()), all.size() + followUps.size(), failed, firstError);
  }

  /** When router0 hangs, a search takes three minutes to fail. The first error names the cause. */
  private void checkTime(Instant deadline) {
    if (!clock.instant().isBefore(deadline)) {
      throw new SearchException("no time left");
    }
  }

  private void record(NewsLocalityEntity locality, String status, String note, int added) {
    log.info("[NEWS] {} finished, {}: {}", locality.hashtag(), status, note);
    localities.recordRun(locality.getId(), clock.instant(), status, note, added);
  }
}
