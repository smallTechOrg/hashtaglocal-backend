package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.smalltech.hashtaglocal_backend.config.TimeConstants;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.model.response.NewsListResponseData;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsChannelRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSearchRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSourceRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsStoryRepository;
import org.smalltech.hashtaglocal_backend.service.ai.AiFailure;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.news.NewsJudgement.Scope;
import org.smalltech.hashtaglocal_backend.service.news.NewsSearchClient.SearchException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** From a search result to the app and back, with the real database; only router0 is faked. */
@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class NewsFlowTest {

  /** A clock the test can move. */
  private static final class TestClock extends Clock {
    private Instant now = Instant.parse("2026-12-29T03:00:00Z");

    @Override
    public ZoneId getZone() {
      return TimeConstants.APP_ZONE;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Autowired private NewsChannelRepository channels;
  @Autowired private NewsSearchRepository searches;
  @Autowired private NewsSourceRepository sources;
  @Autowired private NewsStoryRepository stories;
  @Autowired private LocalityRepository localities;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private EntityManager db;

  private final TestClock clock = new TestClock();
  private final NewsFilter filter = mock(NewsFilter.class);
  private final NewsSearchClient search = mock(NewsSearchClient.class);
  private NewsChannelEntity channel;
  private NewsRunService runs;
  private NewsService news;

  @BeforeEach
  void setUp() {
    NewsImportService imports =
        new NewsImportService(
            filter, stories, sources, localities, new TransactionTemplate(transactions), clock);
    runs = new NewsRunService(channels, searches, search, imports, filter, clock);
    news = new NewsService(stories, sources, channels, clock);
    channel =
        channels.save(NewsChannelEntity.builder().hashtag("#testcity").brief("Roads").build());
    searches.save(NewsSearchEntity.builder().channelId(channel.getId()).query("roads").build());
    when(filter.isConfigured()).thenReturn(true);
  }

  private static NewsPage page(String url) {
    return new NewsPage(
        url, "Road closed", "The road will be closed.", true, LocalDate.of(2026, 12, 28));
  }

  /** An answer that keeps the page; change it with the arguments that matter to the test. */
  private static NewsJudgement keep(String headline, LocalDate endsOn, Long sameAs, boolean isNew) {
    return new NewsJudgement(
        NewsVerdict.KEEP,
        "Many commuters",
        Scope.WHOLE_PLACE,
        null,
        NewsCategory.TRAFFIC,
        headline,
        "It is shut.",
        "Ring Road",
        null,
        endsOn,
        List.of("road will be closed"),
        sameAs,
        isNew,
        "router0/m");
  }

  private void searchFinds(String... urls) {
    List<NewsPage> found = new ArrayList<>();
    for (String url : urls) {
      found.add(page(url));
    }
    when(search.search(eq("roads"), any(), any(), any())).thenReturn(found);
  }

  private void filterSays(String url, NewsJudgement answer) {
    when(filter.judge(argThat(p -> p != null && p.url().equals(url)), any(), any()))
        .thenReturn(answer);
  }

  private void run() {
    runs.run();
    db.flush();
    db.clear();
    channel = channels.findById(channel.getId()).orElseThrow();
  }

  private NewsStoryEntity story(String url) {
    return stories.findAll().stream().filter(s -> s.getUrl().equals(url)).findFirst().orElseThrow();
  }

  private Long approved(String url) {
    Long id = story(url).getId();
    news.approve(id, 1L);
    db.flush();
    db.clear();
    return id;
  }

  @Test
  void aStoryIsPublicOnlyAfterOpsApprovesItAndUntilItEnds() {
    searchFinds("https://a.example/1");
    filterSays(
        "https://a.example/1", keep("Ring Road shut", LocalDate.of(2027, 1, 2), null, false));

    run();
    assertThat(news.publicStories("testcity")).isEmpty();
    assertThat(news.list(NewsStatus.PENDING, 0, 50).total()).isEqualTo(1);
    assertThat(channel.getLastStatus()).isEqualTo("ok");
    assertThat(channel.getLastNewCount()).isEqualTo(1);

    approved("https://a.example/1");
    NewsListResponseData.Story shown = news.publicStories("#TestCity").getFirst();
    assertThat(shown.headline()).isEqualTo("Ring Road shut");
    assertThat(shown.hashtags()).containsExactly("#testcity", "#india");
    assertThat(shown.sources())
        .containsExactly(new NewsListResponseData.Source("a.example", "https://a.example/1"));
    assertThat(news.publicStories(null)).hasSize(1);
    assertThat(news.publicStories("india")).hasSize(1);
    assertThat(news.publicStories("koramangala")).isEmpty();

    clock.now = Instant.parse("2027-01-02T18:00:00Z"); // still 2 January in India
    assertThat(news.publicStories("testcity")).hasSize(1);
    clock.now = Instant.parse("2027-01-02T18:31:00Z"); // 3 January in India
    assertThat(news.publicStories("testcity")).isEmpty();
  }

  @Test
  void aPageIsReadOnlyOnce() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("A", null, null, false));
    run();
    run();
    verify(filter, times(1)).judge(any(), any(), any());
    assertThat(channel.getLastNote()).startsWith("0 new pages");
  }

  @Test
  void aPageWhoseAiCallFailedIsReadByTheNextRun() {
    searchFinds("https://a.example/1");
    when(filter.judge(any(), any(), any())).thenThrow(new IllegalStateException("bad reply"));
    run();
    assertThat(stories.count()).isZero();
    assertThat(channel.getLastStatus()).isEqualTo("error");

    org.mockito.Mockito.reset(filter);
    when(filter.isConfigured()).thenReturn(true);
    filterSays("https://a.example/1", keep("A", null, null, false));
    run();
    assertThat(story("https://a.example/1").getStatus()).isEqualTo(NewsStatus.PENDING);
    assertThat(channel.getLastStatus()).isEqualTo("ok");
  }

  @Test
  void theRunStopsWhenTheAiNeedsFixing() {
    searchFinds("https://a.example/1", "https://a.example/2");
    when(filter.judge(any(), any(), any()))
        .thenThrow(new AiProviderException("key rejected", AiFailure.AUTH_FAILED));
    run();
    verify(filter, times(1)).judge(any(), any(), any());
    assertThat(channel.getLastNote()).contains("Stopped early: key rejected");
  }

  @Test
  void oneFailedSearchDoesNotStopTheOthers() {
    searches.save(NewsSearchEntity.builder().channelId(channel.getId()).query("power").build());
    when(search.search(eq("power"), any(), any(), any()))
        .thenThrow(new SearchException("router0 is down"));
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("A", null, null, false));
    run();
    assertThat(channel.getLastStatus()).isEqualTo("partial");
    assertThat(channel.getLastNote()).contains("1 searches failed: router0 is down");
    assertThat(stories.count()).isEqualTo(1);
    assertThat(searches.findAll())
        .extracting(NewsSearchEntity::getLastError)
        .containsExactlyInAnyOrder(null, "router0 is down");
  }

  @Test
  void aSecondPageAboutTheSameStoryOnlyAddsASource() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("Ring Road shut", null, null, false));
    run();
    Long id = approved("https://a.example/1");

    searchFinds("https://b.example/2");
    filterSays("https://b.example/2", keep("Closure on Ring Road", null, id, false));
    run();

    assertThat(story("https://b.example/2").getStatus()).isEqualTo(NewsStatus.DUPLICATE);
    assertThat(news.publicStories("testcity"))
        .singleElement()
        .satisfies(
            s ->
                assertThat(s.sources())
                    .extracting(NewsListResponseData.Source::name)
                    .containsExactly("a.example", "b.example"));
  }

  @Test
  void anUpdateTakesOverOnlyWhenOpsApprovesIt() {
    searchFinds("https://a.example/1");
    filterSays(
        "https://a.example/1", keep("Shut till 2 Jan", LocalDate.of(2027, 1, 2), null, false));
    run();
    Long old = approved("https://a.example/1");

    searchFinds("https://a.example/2");
    filterSays("https://a.example/2", keep("Shut till 9 Jan", LocalDate.of(2027, 1, 9), old, true));
    run();

    assertThat(news.publicStories("testcity"))
        .extracting(NewsListResponseData.Story::headline)
        .containsExactly("Shut till 2 Jan");
    NewsAdminData.Story waiting = news.list(NewsStatus.PENDING, 0, 50).stories().getFirst();
    assertThat(waiting.replaces().headline()).isEqualTo("Shut till 2 Jan");

    approved("https://a.example/2");
    assertThat(news.publicStories("testcity"))
        .extracting(NewsListResponseData.Story::headline)
        .containsExactly("Shut till 9 Jan");
    assertThat(story("https://a.example/1").getStatus()).isEqualTo(NewsStatus.REPLACED);
  }

  @Test
  void anUpdateReplacesAStoryNobodyReviewedYet() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("Shut till 2 Jan", null, null, false));
    run();
    Long first = story("https://a.example/1").getId();
    searchFinds("https://a.example/2");
    filterSays("https://a.example/2", keep("Shut till 9 Jan", null, first, true));
    run();
    assertThat(news.list(NewsStatus.PENDING, 0, 50).stories())
        .extracting(NewsAdminData.Story::headline)
        .containsExactly("Shut till 9 Jan");
  }

  @Test
  void theNextPageIsComparedWithTheWaitingUpdateNotTheOldStory() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("Old", null, null, false));
    run();
    Long old = approved("https://a.example/1");
    searchFinds("https://a.example/2");
    filterSays("https://a.example/2", keep("Update", null, old, true));
    run();
    assertThat(stories.findCurrent(channel.getId(), LocalDate.now(clock)))
        .extracting(NewsStoryEntity::getHeadline)
        .containsExactly("Update");
  }

  @Test
  void aRejectedStoryDoesNotComeBackFromAnotherPaper() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("Minister's wish", null, null, false));
    run();
    Long id = story("https://a.example/1").getId();
    news.reject(id, " only talk ", 1L);

    searchFinds("https://b.example/2", "https://b.example/3");
    filterSays("https://b.example/2", keep("Wish of a minister", null, id, false));
    filterSays("https://b.example/3", keep("Work starts Monday", null, id, true));
    run();

    assertThat(story("https://b.example/2").getStatus()).isEqualTo(NewsStatus.DUPLICATE);
    NewsStoryEntity withNews = story("https://b.example/3");
    assertThat(withNews.getStatus()).isEqualTo(NewsStatus.PENDING);
    assertThat(withNews.getChecks())
        .contains("Ops rejected an earlier version")
        .contains("only talk");
  }

  @Test
  void opsCanBringBackADroppedPageAndTheFilterLearnsFromIt() {
    searchFinds("https://a.example/1");
    NewsJudgement drop =
        new NewsJudgement(
            NewsVerdict.DROP,
            "Not about roads",
            Scope.ELSEWHERE,
            null,
            NewsCategory.OTHER,
            null,
            null,
            null,
            null,
            null,
            List.of(),
            null,
            false,
            "router0/m");
    filterSays("https://a.example/1", drop);
    run();
    NewsStoryEntity dropped = story("https://a.example/1");
    assertThat(dropped.getStatus()).isEqualTo(NewsStatus.DROPPED);
    assertThat(dropped.getHeadline()).isEqualTo("Road closed"); // the page's title
    assertThat(channel.getLastNewCount()).isZero();

    approved("https://a.example/1");
    assertThat(news.publicStories("testcity")).hasSize(1);

    searchFinds("https://a.example/2");
    filterSays("https://a.example/2", keep("B", null, null, false));
    run();
    ArgumentCaptor<NewsFilter.Context> context = ArgumentCaptor.forClass(NewsFilter.Context.class);
    verify(filter, times(2)).judge(any(), any(), context.capture());
    assertThat(context.getValue().corrections())
        .extracting(NewsStoryEntity::getUrl)
        .containsExactly("https://a.example/1");
  }

  @Test
  void turningASourceOffHidesItsStoriesButKeepsOthersThatReportIt() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("A", null, null, false));
    run();
    Long id = approved("https://a.example/1");
    NewsSourceEntity source = sources.findByKey("a.example").orElseThrow();
    source.setShowInApp(false);
    sources.saveAndFlush(source);
    assertThat(news.publicStories("testcity")).isEmpty();

    searchFinds("https://b.example/2");
    filterSays("https://b.example/2", keep("A too", null, id, false));
    run();
    assertThat(news.publicStories("testcity"))
        .singleElement()
        .satisfies(
            s ->
                assertThat(s.sources())
                    .extracting(NewsListResponseData.Source::name)
                    .containsExactly("b.example"));
  }

  @Test
  void longRunningStoriesAreSearchedAgainEveryThreeDays() {
    searchFinds("https://a.example/1");
    filterSays(
        "https://a.example/1", keep("Ring Road shut", LocalDate.of(2027, 3, 1), null, false));
    run();
    approved("https://a.example/1");
    // The database sets created_at from the real clock.
    db.createQuery("UPDATE NewsStoryEntity s SET s.createdAt = :at")
        .setParameter("at", clock.now)
        .executeUpdate();
    db.clear();

    run();
    verify(search, never()).search(eq("Ring Road shut"), anyString(), any(), any());

    clock.now = clock.now.plus(Duration.ofDays(3)).plusSeconds(60);
    when(search.search(eq("Ring Road shut"), any(), any(), any())).thenReturn(List.of());
    run();
    run();
    verify(search, times(1)).search(eq("Ring Road shut"), anyString(), any(), any());
  }

  @Test
  void oldPagesAreNotRead() {
    NewsPage old = new NewsPage("https://a.example/1", "t", "x", true, LocalDate.of(2026, 11, 1));
    when(search.search(any(), any(), any(), any())).thenReturn(List.of(old));
    run();
    verify(filter, never()).judge(any(), any(), any());
  }

  @Test
  void nothingHappensWithoutAKey() {
    when(filter.isConfigured()).thenReturn(false);
    run();
    verify(search, never()).search(any(), any(), any(), any());
    assertThat(channel.getLastRunAt()).isNull();
  }

  @Test
  void opsCanAddAStoryTheSearchMissed() {
    NewsAdminInput.Story input =
        new NewsAdminInput.Story(
            "https://paper.example/9?utm_source=x",
            " Water cut ",
            "No water on 3 January.",
            NewsCategory.WATER,
            "TestCity",
            " ",
            LocalDate.of(2027, 1, 3),
            null,
            null);
    NewsAdminData.Story added = news.add(input, 1L);
    assertThat(added.status()).isEqualTo(NewsStatus.APPROVED);
    assertThat(added.url()).isEqualTo("https://paper.example/9");
    assertThat(added.place()).isNull();
    assertThat(added.showUntil()).isEqualTo(LocalDate.of(2027, 1, 10));
    assertThat(news.publicStories("testcity")).hasSize(1);

    assertThatThrownBy(() -> news.add(input, 1L))
        .isInstanceOfSatisfying(
            NewsException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
  }

  @Test
  void aStoryWhoseLastDayHasPassedCannotBeApproved() {
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("A", LocalDate.of(2026, 12, 30), null, false));
    run();
    clock.now = clock.now.plus(Duration.ofDays(5));
    Long id = story("https://a.example/1").getId();
    assertThatThrownBy(() -> news.approve(id, 1L)).hasMessageContaining("last day has passed");
  }
}
