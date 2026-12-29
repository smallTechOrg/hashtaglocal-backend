package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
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
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSettingsEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.model.response.NewsListResponseData;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSearchRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSettingsRepository;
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

  @Autowired private NewsLocalityRepository newsLocalities;
  @Autowired private NewsSettingsRepository settings;
  @Autowired private NewsSearchRepository searches;
  @Autowired private NewsSourceRepository sources;
  @Autowired private NewsStoryRepository stories;
  @Autowired private LocalityRepository localities;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private EntityManager db;

  private final TestClock clock = new TestClock();
  private final NewsFilter filter = mock(NewsFilter.class);
  private final NewsSearchClient search = mock(NewsSearchClient.class);
  private NewsLocalityEntity city;
  private NewsRunService runs;
  private NewsService news;

  @BeforeEach
  void setUp() {
    NewsImportService imports =
        new NewsImportService(
            filter,
            stories,
            sources,
            newsLocalities,
            settings,
            new TransactionTemplate(transactions),
            db,
            clock);
    runs =
        new NewsRunService(
            newsLocalities, searches, search, imports, filter, clock, Duration.ofMillis(20));
    news = new NewsService(stories, sources, localities, clock);
    settings.save(new NewsSettingsEntity(NewsSettingsEntity.ONLY_ROW, "Roads", null));
    Locality country = localities.save(locality("Testland", null));
    city = withNews(localities.save(locality("Testcity", country)));
    addSearch("roads");
  }

  /** "Testcity" has the hashtag #testcity. */
  private static Locality locality(String name, Locality parent) {
    String hashtag = "#" + name.toLowerCase(java.util.Locale.ROOT);
    return Locality.builder().hashtag(hashtag).name(name).parent(parent).build();
  }

  private NewsLocalityEntity withNews(Locality locality) {
    Locality current = localities.findById(locality.getId()).orElseThrow();
    return newsLocalities.saveAndFlush(NewsLocalityEntity.builder().locality(current).build());
  }

  private void addSearch(String words) {
    searches.save(
        NewsSearchEntity.builder()
            .category(NewsCategory.OTHER)
            .query("{locality} " + words)
            .build());
  }

  private NewsLocalityEntity reload(NewsLocalityEntity locality) {
    db.flush();
    db.clear();
    return newsLocalities.findWithLocality(locality.getId()).orElseThrow();
  }

  private NewsJudgement answer(
      NewsVerdict verdict, Scope scope, String area, LocalDate endsOn, Long sameAs, boolean isNew) {
    NewsJudgement a = keep("Something", endsOn, sameAs, isNew);
    return new NewsJudgement(
        verdict,
        a.reason(),
        scope,
        area,
        a.category(),
        a.headline(),
        a.summary(),
        a.place(),
        null,
        endsOn,
        a.proof(),
        sameAs,
        isNew,
        a.judgedBy());
  }

  /** The filter is unsure and writes neither headline nor summary. */
  private static NewsJudgement noText() {
    NewsJudgement a = keep(null, null, null, false);
    return new NewsJudgement(
        NewsVerdict.UNSURE,
        a.reason(),
        a.scope(),
        null,
        a.category(),
        null,
        null,
        null,
        null,
        null,
        a.proof(),
        null,
        false,
        a.judgedBy());
  }

  private static NewsPage page(String url) {
    return page(url, LocalDate.of(2026, 12, 28));
  }

  private static NewsPage page(String url, LocalDate publishedOn) {
    return new NewsPage(url, "Road closed", "The road will be closed.", true, publishedOn);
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
    when(search.search(eq("Testcity roads"), any(), any())).thenReturn(found);
  }

  private void filterSays(String url, NewsJudgement answer) {
    when(filter.judge(argThat(p -> p != null && p.url().equals(url)), any(), any()))
        .thenReturn(answer);
  }

  /** Runs the city now; it may have run today already. */
  private void run() {
    runs.run(city.getId());
    city = reload(city);
  }

  private NewsStoryEntity story(String url) {
    return stories.findAll().stream().filter(s -> s.getUrl().equals(url)).findFirst().orElseThrow();
  }

  /** One run that finds only this page; returns its story's id. */
  private Long found(String url, NewsJudgement answer) {
    return foundOn(LocalDate.of(2026, 12, 28), url, answer);
  }

  /** The same, for a page published on this day; null when that is not known. */
  private Long foundOn(LocalDate publishedOn, String url, NewsJudgement answer) {
    when(search.search(eq("Testcity roads"), any(), any()))
        .thenReturn(List.of(page(url, publishedOn)));
    filterSays(url, answer);
    run();
    return story(url).getId();
  }

  private void rejected(String url, String note) {
    news.reject(story(url).getId(), note, 1L);
    db.flush();
    db.clear();
  }

  private List<String> shown() {
    return news.publicStories("testcity").stream()
        .map(NewsListResponseData.Story::headline)
        .toList();
  }

  private List<String> waiting() {
    return news.list(NewsStatus.PENDING, 0, 50).stories().stream()
        .map(NewsAdminData.Story::headline)
        .toList();
  }

  private static LocalDate jan(int day) {
    return LocalDate.of(2027, 1, day);
  }

  private Long approved(String url) {
    clock.now = clock.now.plusSeconds(60);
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
    assertThat(city.getLastStatus()).isEqualTo("ok");
    assertThat(city.getLastNewCount()).isEqualTo(1);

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
    assertThat(city.getLastNote()).startsWith("0 new pages");
  }

  @Test
  void aPageWhoseAiCallFailedIsReadByTheNextRun() {
    searchFinds("https://a.example/1");
    when(filter.judge(any(), any(), any())).thenThrow(new IllegalStateException("bad reply"));
    run();
    assertThat(stories.count()).isZero();
    assertThat(city.getLastStatus()).isEqualTo("partial");

    org.mockito.Mockito.reset(filter);
    filterSays("https://a.example/1", keep("A", null, null, false));
    run();
    assertThat(story("https://a.example/1").getStatus()).isEqualTo(NewsStatus.PENDING);
    assertThat(city.getLastStatus()).isEqualTo("ok");
  }

  @Test
  void theRunStopsWhenTheAiNeedsFixing() {
    searchFinds("https://a.example/1", "https://a.example/2");
    when(filter.judge(any(), any(), any()))
        .thenThrow(new AiProviderException("key rejected", AiFailure.AUTH_FAILED));
    run();
    verify(filter, times(1)).judge(any(), any(), any());
    assertThat(city.getLastNote()).contains("Stopped early: key rejected");
  }

  @Test
  void oneFailedSearchDoesNotStopTheOthers() {
    addSearch("power");
    when(search.search(eq("Testcity power"), any(), any()))
        .thenThrow(new SearchException("router0 is down"));
    searchFinds("https://a.example/1");
    filterSays("https://a.example/1", keep("A", null, null, false));
    run();
    assertThat(city.getLastStatus()).isEqualTo("partial");
    assertThat(city.getLastNote()).contains("1 searches failed: router0 is down");
    assertThat(stories.count()).isEqualTo(1);
    assertThat(searches.findAll())
        .extracting(NewsSearchEntity::getLastError)
        .containsExactlyInAnyOrder(null, "router0 is down");
  }

  @Test
  void otherPagesAboutAStoryAddTheSourcesThatOpsSaw() {
    Long id = found("https://a.example/1", keep("Ring Road shut", null, null, false));
    found("https://b.example/2", keep("Closure on Ring Road", null, id, false));
    found(
        "https://c.example/3",
        answer(NewsVerdict.UNSURE, Scope.WHOLE_PLACE, null, null, id, false));
    approved("https://a.example/1");
    found("https://spam.example/4", keep("Ring Road shut!", null, id, false));

    for (String url :
        List.of("https://b.example/2", "https://c.example/3", "https://spam.example/4")) {
      assertThat(story(url).getStatus()).isEqualTo(NewsStatus.DUPLICATE);
    }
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
  void anUpdateOfAWaitingStoryStandsInForItUntilItIsRejected() {
    Long first = found("https://a.example/1", keep("Shut till 2 Jan", jan(2), null, false));
    found("https://a.example/2", keep("Shut till 9 Jan", jan(9), first, true));
    assertThat(waiting()).containsExactly("Shut till 9 Jan");
    assertThat(news.list(NewsStatus.PENDING, 0, 50).stories().getFirst().replaces().headline())
        .isEqualTo("Shut till 2 Jan");

    rejected("https://a.example/2", "wrong road");
    assertThat(waiting()).containsExactly("Shut till 2 Jan");
    approved("https://a.example/2"); // changed their mind
    assertThat(shown()).containsExactly("Shut till 9 Jan");
    assertThat(waiting()).isEmpty();
  }

  @Test
  void anOlderPageDoesNotReplaceANewerStory() {
    Long first = found("https://a.example/1", keep("Shut till 9 Jan", jan(9), null, false));
    foundOn(LocalDate.of(2026, 12, 27), "https://b.example/2", keep("Till 2", jan(2), first, true));
    assertThat(waiting()).containsExactly("Shut till 9 Jan");
    assertThat(story("https://b.example/2").getStatus()).isEqualTo(NewsStatus.DUPLICATE);
  }

  @Test
  void aPageOfTheSameOrAnUnknownDayCanUpdateAStory() {
    Long first = found("https://a.example/1", keep("Shut till 9 Jan", jan(9), null, false));
    Long second = found("https://b.example/2", keep("Till 5", jan(5), first, true));
    assertThat(waiting()).containsExactly("Till 5");
    foundOn(null, "https://c.example/3", keep("Till 7", jan(7), second, true));
    assertThat(waiting()).containsExactly("Till 7");
  }

  @Test
  void anOlderPageThatSaysItIsOverIsLeftOut() {
    Long first = found("https://a.example/1", keep("Shut till 9 Jan", jan(9), null, false));
    NewsJudgement over = answer(NewsVerdict.DROP, Scope.WHOLE_PLACE, null, null, first, true);
    foundOn(LocalDate.of(2026, 12, 27), "https://b.example/2", over);
    assertThat(story("https://b.example/2").getStatus()).isEqualTo(NewsStatus.DROPPED);
    assertThat(waiting()).containsExactly("Shut till 9 Jan");
  }

  @Test
  void anUncertainUpdateIsLinkedTooSoTwoVersionsAreNeverPublic() {
    Long first = found("https://a.example/1", keep("Shut till 2 Jan", jan(2), null, false));
    NewsJudgement unsure = answer(NewsVerdict.UNSURE, Scope.WHOLE_PLACE, null, jan(9), first, true);
    found("https://b.example/2", unsure);
    approved("https://a.example/1");
    approved("https://b.example/2");
    assertThat(shown()).containsExactly("Something");
  }

  @Test
  void anUpdateOfARejectedUpdateStillReplacesThePublicStory() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    Long b = found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    rejected("https://b.example/2", null);
    found("https://c.example/3", keep("Till 12 Jan", jan(12), b, true));
    assertThat(news.list(NewsStatus.PENDING, 0, 50).stories().getFirst().replaces().headline())
        .isEqualTo("Till 2 Jan");
    approved("https://c.example/3");
    assertThat(shown()).containsExactly("Till 12 Jan");
  }

  @Test
  void takingAnUpdateDownPutsTheOldStoryBackInTheQueue() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    approved("https://b.example/2");
    assertThatThrownBy(() -> news.approve(a, 1L))
        .isInstanceOfSatisfying(
            NewsException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));

    rejected("https://b.example/2", null);
    assertThat(shown()).isEmpty();
    assertThat(waiting()).containsExactly("Till 2 Jan");
    approved("https://a.example/1");
    assertThat(shown()).containsExactly("Till 2 Jan");
  }

  @Test
  void aTrueStoryIsNotLostWithSeveralWrongUpdates() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    Long b = found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    found("https://c.example/3", keep("Till 12 Jan", jan(12), b, true));
    approved("https://c.example/3");
    rejected("https://c.example/3", null);
    // The one that was public comes back, not the update nobody approved.
    assertThat(waiting()).containsExactly("Till 2 Jan");
  }

  @Test
  void rejectingAnUpdateBringsNothingBackWhileAnotherVersionIsPublic() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    Long b = found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    approved("https://b.example/2");
    found("https://c.example/3", keep("Till 12 Jan", jan(12), b, true));
    rejected("https://c.example/3", null);
    assertThat(shown()).containsExactly("Till 9 Jan");
    assertThat(waiting()).isEmpty();
  }

  @Test
  void aWaitingUpdateWhoseLastDayPassedDoesNotKeepTheTrueStoryAway() {
    Long a = found("https://a.example/1", keep("Till 20 Jan", jan(20), null, false));
    approved("https://a.example/1");
    Long b = found("https://b.example/2", keep("Wrong, till 22 Jan", jan(22), a, true));
    approved("https://b.example/2");
    found("https://c.example/3", keep("Till 2 Jan", jan(2), b, true));
    clock.now = clock.now.plus(Duration.ofDays(6));
    rejected("https://b.example/2", null);
    assertThat(waiting()).containsExactly("Till 20 Jan");
  }

  @Test
  void onlyAVersionThatIsStillCurrentComesBack() {
    Long a = found("https://a.example/1", keep("Till 20 Jan", jan(20), null, false));
    approved("https://a.example/1");
    Long b = found("https://b.example/2", keep("Till 2 Jan", jan(2), a, true));
    approved("https://b.example/2");
    found("https://c.example/3", keep("Till 22 Jan", jan(22), b, true));
    approved("https://c.example/3");
    clock.now = clock.now.plus(Duration.ofDays(6));
    rejected("https://c.example/3", null);
    assertThat(waiting()).containsExactly("Till 20 Jan");
  }

  @Test
  void aWaitingUpdateShowsThePublicStoryItWouldReplace() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    rejected("https://b.example/2", null);
    found("https://c.example/3", keep("Till 12 Jan", jan(12), a, true));
    approved("https://b.example/2");
    NewsAdminData.Story card = news.list(NewsStatus.PENDING, 0, 50).stories().getFirst();
    assertThat(card.headline()).isEqualTo("Till 12 Jan");
    assertThat(card.replaces().headline()).isEqualTo("Till 9 Jan");
  }

  @Test
  void anUpdateOfAWaitingUpdateShowsThePublicStoryToo() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    Long b = found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    found("https://c.example/3", keep("Till 12 Jan", jan(12), b, true));
    NewsAdminData.Story card = news.list(NewsStatus.PENDING, 0, 50).stories().getFirst();
    assertThat(card.headline()).isEqualTo("Till 12 Jan");
    assertThat(card.replaces().headline()).isEqualTo("Till 2 Jan");
  }

  @Test
  void takingDownAnUpdateThatWasBroughtBackReturnsToTheOnePublicBefore() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    rejected("https://b.example/2", null);
    found("https://c.example/3", keep("Till 12 Jan", jan(12), a, true));
    approved("https://c.example/3");
    approved("https://b.example/2");
    rejected("https://b.example/2", null);
    assertThat(waiting()).containsExactly("Till 12 Jan");
  }

  @Test
  void bringingARejectedUpdateBackReplacesTheOneThatTookOver() {
    Long a = found("https://a.example/1", keep("Till 2 Jan", jan(2), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", keep("Till 9 Jan", jan(9), a, true));
    rejected("https://b.example/2", null);
    found("https://c.example/3", keep("Till 12 Jan", jan(12), a, true));
    approved("https://c.example/3");
    approved("https://b.example/2");
    assertThat(shown()).containsExactly("Till 9 Jan");
  }

  @Test
  void newsThatItIsOverReachesOpsAndEndsTheOldStory() {
    Long a = found("https://a.example/1", keep("Shut till 10 Jan", jan(10), null, false));
    approved("https://a.example/1");
    LocalDate yesterday = LocalDate.of(2026, 12, 28);
    found("https://b.example/2", keep("Reopened early", yesterday, a, true));
    assertThat(waiting()).containsExactly("Reopened early");
    assertThat(story("https://b.example/2").getChecks()).contains("Already over");

    clock.now = clock.now.plus(Duration.ofDays(2)); // Ops need not be quick
    approved("https://b.example/2");
    assertThat(shown()).containsExactly("Reopened early");
  }

  @Test
  void aDroppedPageThatIsOverCannotGoPublicByOneClick() {
    LocalDate yesterday = LocalDate.of(2026, 12, 28);
    Long id = found("https://a.example/1", keep("Shut till yesterday", yesterday, null, false));
    assertThat(story("https://a.example/1").getStatus()).isEqualTo(NewsStatus.DROPPED);
    assertThatThrownBy(() -> news.approve(id, 1L)).hasMessageContaining("last day has passed");
  }

  @Test
  void aDropThatChangesACurrentStoryReachesOpsUnderThatStorysHashtag() {
    Long a = found("https://a.example/1", keep("Shut till 10 Jan", jan(10), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", answer(NewsVerdict.DROP, Scope.ONE_AREA, "Hebbal", null, a, true));
    NewsStoryEntity update = story("https://b.example/2");
    assertThat(update.getStatus()).isEqualTo(NewsStatus.PENDING);
    assertThat(update.getVerdict()).isEqualTo(NewsVerdict.UNSURE);
    assertThat(update.getHashtag()).isEqualTo("#testcity");

    // Nobody sees a rejected story, so nothing has to be corrected.
    Long c = found("https://c.example/3", keep("Never true", null, null, false));
    rejected("https://c.example/3", "never true");
    found("https://d.example/4", answer(NewsVerdict.DROP, Scope.WHOLE_PLACE, null, null, c, true));
    assertThat(story("https://d.example/4").getStatus()).isEqualTo(NewsStatus.DROPPED);
  }

  @Test
  void anUpdateThatExpiredWhileWaitingDoesNotHideThePublicStoryFromTheFilter() {
    Long a =
        found("https://a.example/1", keep("Till March", LocalDate.of(2027, 3, 21), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", keep("Open one day", LocalDate.of(2026, 12, 30), a, true));
    clock.now = clock.now.plus(Duration.ofDays(3));
    assertThat(stories.findCurrent(List.of("#testcity"), LocalDate.now(clock)))
        .extracting(NewsStoryEntity::getHeadline)
        .containsExactly("Till March");
  }

  @Test
  void aRunSeesWhatOpsDecidedMeanwhile() {
    Long first = found("https://a.example/1", keep("First", null, null, false));
    searchFinds("https://a.example/2", "https://a.example/3");
    filterSays("https://a.example/3", keep("Third", null, null, false));
    when(filter.judge(argThat(p -> p != null && p.url().endsWith("/2")), any(), any()))
        .thenAnswer(
            call -> {
              db.createNativeQuery("UPDATE news_stories SET headline = 'Edited' WHERE id = :id")
                  .setParameter("id", first)
                  .executeUpdate();
              return keep("Second", null, null, false);
            });
    run();
    ArgumentCaptor<NewsFilter.Context> context = ArgumentCaptor.forClass(NewsFilter.Context.class);
    verify(filter, times(3)).judge(any(), any(), context.capture());
    assertThat(context.getValue().currentStories())
        .extracting(NewsStoryEntity::getHeadline)
        .containsExactly("Edited", "Second");
  }

  @Test
  void aNeighbourhoodStoryNeverAppearsUnderTheCity() {
    found(
        "https://a.example/1",
        answer(NewsVerdict.KEEP, Scope.ONE_AREA, "HSR Layout", null, null, false));
    NewsStoryEntity dropped = story("https://a.example/1");
    assertThat(dropped.getStatus()).isEqualTo(NewsStatus.DROPPED);
    assertThat(dropped.getReason()).isEqualTo("Only about HSR Layout");
    assertThatThrownBy(() -> news.approve(dropped.getId(), 1L))
        .hasMessageContaining("which hashtag");

    // The app has a city with the name of this neighbourhood, somewhere else.
    localities.save(locality("Namesake", city.getLocality().getParent()));
    found(
        "https://a.example/2",
        answer(NewsVerdict.KEEP, Scope.ONE_AREA, "Namesake", null, null, false));
    NewsStoryEntity namesake = story("https://a.example/2");
    assertThat(namesake.getStatus()).isEqualTo(NewsStatus.DROPPED);
    assertThatThrownBy(() -> news.approve(namesake.getId(), 1L))
        .hasMessageContaining("which hashtag");
  }

  @Test
  void aPageDroppedOnAnExtractIsReadAgainWhenItsTextIsThere() {
    NewsPage extract = new NewsPage("https://a.example/1", "t", "Ring", false, null);
    when(search.search(eq("Testcity roads"), any(), any())).thenReturn(List.of(extract));
    filterSays(
        "https://a.example/1",
        answer(NewsVerdict.DROP, Scope.WHOLE_PLACE, null, null, null, false));
    run();
    run();
    verify(filter, times(1)).judge(any(), any(), any());

    found("https://a.example/1", keep("Ring Road shut", null, null, false));
    assertThat(waiting()).containsExactly("Ring Road shut");
    assertThat(stories.count()).isEqualTo(1);
  }

  @Test
  void aPageDroppedOnAnExtractIsNotReadAgainOnceOpsAddedIt() {
    localities.save(locality("Testarea", city.getLocality()));
    NewsPage extract = new NewsPage("https://a.example/1", "t", "Ring", false, null);
    when(search.search(any(), any(), any())).thenReturn(List.of(extract));
    filterSays(
        "https://a.example/1",
        answer(NewsVerdict.DROP, Scope.WHOLE_PLACE, null, null, null, false));
    run();
    news.add(written("https://a.example/1", "testarea"), 1L);
    searchFinds("https://a.example/1");
    run();
    verify(filter, times(1)).judge(any(), any(), any());
  }

  @Test
  void anEditOfADroppedStoryIsNotUndoneByTheNextRun() {
    NewsPage extract = new NewsPage("https://a.example/1", "t", "Ring", false, null);
    when(search.search(eq("Testcity roads"), any(), any())).thenReturn(List.of(extract));
    filterSays(
        "https://a.example/1",
        answer(NewsVerdict.DROP, Scope.WHOLE_PLACE, null, null, null, false));
    run();
    news.edit(
        story("https://a.example/1").getId(),
        new NewsAdminInput.Story(
            null, "By Ops", "By Ops.", NewsCategory.TRAFFIC, "testcity", null, null, null, null));
    found("https://a.example/1", keep("By the AI", null, null, false));
    assertThat(story("https://a.example/1").getHeadline()).isEqualTo("By Ops");
  }

  @Test
  void searchesThatHangDoNotOutlastTheServer() {
    for (int i = 0; i < 12; i++) {
      addSearch("q" + i);
    }
    Instant start = clock.now;
    when(search.search(any(), any(), any()))
        .thenAnswer(
            call -> {
              clock.now = clock.now.plusSeconds(190);
              throw new SearchException("router0 could not be reached");
            });
    assertThat(runs.run()).isFalse();
    assertThat(Duration.between(start, clock.now)).isLessThan(Duration.ofMinutes(29));
    db.clear();
    assertThat(reload(city).getLastNote())
        .contains("13 searches failed: router0 could not be reached");
  }

  @Test
  void noFollowUpSearchStartsAfterTheTimeLimit() {
    found("https://a.example/1", keep("Ring Road shut", LocalDate.of(2027, 3, 1), null, false));
    approved("https://a.example/1");
    clock.now = clock.now.plus(Duration.ofDays(4));
    when(search.search(eq("Testcity roads"), any(), any()))
        .thenAnswer(
            call -> {
              clock.now = clock.now.plus(Duration.ofMinutes(26));
              return List.of();
            });
    run();
    verify(search, never()).search(eq("Ring Road shut"), any(), any());
  }

  @Test
  void everyLocalityRunsOnceADayTheOneThatWaitsLongestFirst() {
    NewsLocalityEntity second = withNews(localities.save(locality("Secondcity", null)));
    when(search.search(any(), any(), any()))
        .thenAnswer(
            call -> {
              clock.now = clock.now.plus(Duration.ofMinutes(10));
              return List.of();
            });
    assertThat(runs.run()).isTrue(); // then it is too late to start the second one
    verify(search, never()).search(eq("Secondcity roads"), any(), any());
    assertThat(reload(second).getLastRunAt()).isNull();
    assertThat(runs.run()).isTrue();
    verify(search).search(eq("Secondcity roads"), any(), any());
    db.clear();
    assertThat(runs.run()).isTrue(); // all done for today
    verify(search, times(2)).search(any(), any(), any());

    clock.now = Instant.parse("2026-12-29T18:31:00Z"); // 30 December in India
    runs.run();
    verify(search, times(2)).search(eq("Testcity roads"), any(), any());
  }

  @Test
  void aLocalityThatIsOffRunsOnlyWhenOpsAsks() {
    city.setEnabled(false);
    newsLocalities.saveAndFlush(city);
    runs.run();
    verify(search, never()).search(any(), any(), any());
    run();
    verify(search).search(any(), any(), any());
    assertThatThrownBy(() -> runs.run(-1L)).hasMessageContaining("not found");
  }

  @Test
  void whenNothingWorksNoOtherLocalityIsTriedAndTheNextCallTriesAgain() {
    withNews(localities.save(locality("Secondcity", null)));
    when(search.search(any(), any(), any())).thenThrow(new SearchException("no credit left"));
    assertThat(runs.run()).isFalse();
    verify(search, times(1)).search(any(), any(), any());
    clock.now = clock.now.plus(Duration.ofMinutes(30));
    assertThat(runs.run()).isFalse();
    verify(search).search(eq("Secondcity roads"), any(), any());
    // Trying costs money, so a failed one waits two hours.
    clock.now = clock.now.plus(Duration.ofMinutes(89));
    assertThat(runs.run()).isTrue();
    verify(search, times(2)).search(any(), any(), any());
    clock.now = clock.now.plus(Duration.ofMinutes(2));
    assertThat(runs.run()).isFalse();
    verify(search, times(2)).search(eq("Testcity roads"), any(), any());
  }

  @Test
  void nothingIsSearchedWhileTheAiIsDown() {
    when(filter.problem()).thenReturn("the key was rejected");
    assertThat(runs.run()).isFalse();
    verify(filter, times(3)).problem();
    verify(search, never()).search(any(), any(), any());
    city = reload(city);
    assertThat(city.getLastStatus()).isEqualTo("error");
    assertThat(city.getLastNote()).contains("Nothing was searched").contains("key was rejected");

    clock.now = clock.now.plus(Duration.ofMinutes(121));
    when(filter.problem()).thenReturn("busy").thenReturn(null);
    assertThat(runs.run()).isTrue();
    assertThat(reload(city).getLastStatus()).isEqualTo("ok");
    // Nothing is due any more, so the AI is not even asked.
    assertThat(runs.run()).isTrue();
    verify(filter, times(5)).problem();
  }

  @Test
  void whenTheAiStopsWorkingHalfwayTheRestIsReadTheSameDay() {
    withNews(localities.save(locality("Secondcity", null)));
    searchFinds("https://a.example/1", "https://a.example/2");
    when(filter.judge(any(), any(), any()))
        .thenReturn(keep("A", null, null, false))
        .thenThrow(new AiProviderException("no credit left", AiFailure.AUTH_FAILED))
        .thenReturn(keep("B", null, null, false));
    assertThat(runs.run()).isFalse();
    verify(search, never()).search(eq("Secondcity roads"), any(), any());
    assertThat(reload(city).getLastNote()).contains("2 new pages, 1 read").contains("Stopped");

    clock.now = clock.now.plus(Duration.ofMinutes(121));
    assertThat(runs.run()).isTrue();
    assertThat(waiting()).containsExactlyInAnyOrder("A", "B");
  }

  @Test
  void theSameSearchFitsACountryACityAndAnAreaInsideOne() {
    Locality country = localities.findByHashtagFlexible("#testland").orElseThrow();
    withNews(country);
    withNews(localities.save(locality("Testarea", city.getLocality())));
    db.flush();
    db.clear();
    runs.run();
    ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
    verify(search, times(3)).search(query.capture(), any(), any());
    assertThat(query.getAllValues())
        .containsExactlyInAnyOrder("Testland roads", "Testcity roads", "Testarea Testcity roads");
  }

  @Test
  void anAreaWithItsOwnNewsFilesItsStoriesItself() {
    Locality area = localities.save(locality("Testarea", city.getLocality()));
    NewsJudgement local = answer(NewsVerdict.KEEP, Scope.ONE_AREA, "Testarea", null, null, false);
    found("https://a.example/1", local);
    assertThat(story("https://a.example/1").getHashtag()).isEqualTo("#testarea");
    assertThat(story("https://a.example/1").getStatus()).isEqualTo(NewsStatus.PENDING);

    NewsLocalityEntity own = withNews(area);
    found("https://a.example/2", local);
    assertThat(story("https://a.example/2").getStatus()).isEqualTo(NewsStatus.DROPPED);
    assertThat(story("https://a.example/2").getReason())
        .isEqualTo("Only about Testarea; the news for #testarea covers it");
    // Its own run knows the story that the city's run filed under its hashtag, and reads the page
    // that the city's run left to it.
    when(search.search(eq("Testarea Testcity roads"), any(), any()))
        .thenReturn(List.of(page("https://a.example/1"), page("https://a.example/2")));
    filterSays("https://a.example/2", keep("In the area", null, null, false));
    runs.run(own.getId());
    own = reload(own);
    assertThat(own.getLastNote()).startsWith("1 new pages, 1 read, 1 for review");
    ArgumentCaptor<NewsFilter.Context> context = ArgumentCaptor.forClass(NewsFilter.Context.class);
    verify(filter, atLeastOnce()).judge(any(), any(), context.capture());
    assertThat(context.getValue().currentStories())
        .extracting(NewsStoryEntity::getUrl)
        .containsExactly("https://a.example/1");

    own.setEnabled(false);
    newsLocalities.saveAndFlush(own);
    found("https://a.example/3", local);
    assertThat(story("https://a.example/3").getStatus()).isEqualTo(NewsStatus.PENDING);
  }

  @Test
  void anAreaWithoutNewsIsCoveredByTheNearestLocalityThatHasSome() {
    localities.save(locality("Testarea", city.getLocality()));
    NewsLocalityEntity country = withNews(city.getLocality().getParent());
    filterSays(
        "https://a.example/1",
        answer(NewsVerdict.KEEP, Scope.ONE_AREA, "Testarea", null, null, false));
    when(search.search(any(), any(), any())).thenReturn(List.of(page("https://a.example/1")));
    runs.run(country.getId());
    run();
    assertThat(stories.findAll())
        .extracting(
            NewsStoryEntity::getLocalityId, NewsStoryEntity::getStatus, NewsStoryEntity::getReason)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple(
                country.getId(),
                NewsStatus.DROPPED,
                "Only about Testarea; the news for #testcity covers it"),
            org.assertj.core.groups.Tuple.tuple(
                city.getId(), NewsStatus.PENDING, "Many commuters"));
  }

  private static NewsAdminInput.Story written(String url, String hashtag) {
    return new NewsAdminInput.Story(
        url, "Lake closed", "Shut.", NewsCategory.WORKS, hashtag, null, null, jan(20), null);
  }

  @Test
  void aStoryOpsAddsForAnAreaIsLookedAfterByTheCitysRun() {
    localities.save(locality("Testarea", city.getLocality()));
    news.add(written("https://a.example/1", "testarea"), 1L);
    Long added = story("https://a.example/1").getId();
    searchFinds("https://a.example/1", "https://a.example/2");
    filterSays(
        "https://a.example/2",
        answer(NewsVerdict.KEEP, Scope.ONE_AREA, "Testarea", null, added, false));
    run();
    assertThat(city.getLastNote()).startsWith("1 new pages"); // not the one Ops added
    assertThat(story("https://a.example/2").getDuplicateOfId()).isEqualTo(added);

    clock.now = clock.now.plus(Duration.ofDays(3)).plusSeconds(60);
    run();
    verify(search).search(eq("Lake closed"), any(), any());

    // What the city's run filed under the area cannot be added once more.
    assertThatThrownBy(() -> news.add(written("https://a.example/2", "testarea"), 1L))
        .hasMessageContaining("was read before");
  }

  @Test
  void anEditCannotFileAStoryUnderAHashtagThatDoesNotExist() {
    found("https://a.example/1", keep("Shut", null, null, false));
    assertThatThrownBy(() -> edit("https://a.example/1", "#tetscity", null, null))
        .hasMessage("No locality in the app has the hashtag #tetscity");
  }

  @Test
  void anEditCannotHideAStoryBeforeItStarts() {
    found("https://a.example/1", keep("Shut", null, null, false));
    assertThatThrownBy(() -> edit("https://a.example/1", "testcity", jan(20), jan(6)))
        .hasMessage("It would leave the app before it starts");
  }

  private void edit(String url, String hashtag, LocalDate startsOn, LocalDate showUntil) {
    news.edit(
        story(url).getId(),
        new NewsAdminInput.Story(
            null,
            "By Ops",
            "By Ops.",
            NewsCategory.TRAFFIC,
            hashtag,
            null,
            startsOn,
            null,
            showUntil));
  }

  @Test
  void aDayWithoutNewPagesIsNoFailure() {
    when(search.search(any(), any(), any())).thenReturn(List.of());
    assertThat(runs.run()).isTrue();
    db.clear();
    assertThat(reload(city).getLastStatus()).isEqualTo(NewsLocalityEntity.STATUS_OK);
  }

  @Test
  void anEditKeepsTheChecksOpsStillHasToSee() {
    NewsPage extract =
        new NewsPage("https://a.example/1", "t", "The road will be closed.", false, null);
    when(search.search(eq("Testcity roads"), any(), any())).thenReturn(List.of(extract));
    filterSays("https://a.example/1", keep("Shut", null, null, false));
    run();
    news.edit(
        story("https://a.example/1").getId(),
        new NewsAdminInput.Story(
            null, "By Ops", "By Ops.", NewsCategory.TRAFFIC, "testcity", null, null, null, null));
    assertThat(story("https://a.example/1").getChecks()).isNotBlank();
  }

  @Test
  void aRunWithoutTimeToReadAnythingIsReported() {
    when(search.search(any(), any(), any()))
        .thenAnswer(
            call -> {
              clock.now = clock.now.plus(Duration.ofMinutes(26));
              return List.of(page("https://a.example/1"));
            });
    assertThat(runs.run()).isFalse();
  }

  @Test
  void onePageTheAiRefusesDoesNotStopTheRunAndIsTriedTwice() {
    searchFinds("https://a.example/bad", "https://a.example/good");
    when(filter.judge(argThat(p -> p != null && p.url().endsWith("bad")), any(), any()))
        .thenThrow(new AiProviderException("rejected the request", AiFailure.BAD_REQUEST));
    filterSays("https://a.example/good", keep("Good", null, null, false));
    run();
    assertThat(waiting()).containsExactly("Good");
    verify(filter, times(3)).judge(any(), any(), any());
    assertThat(city.getLastStatus()).isEqualTo("partial");
    assertThat(city.getLastNote()).contains("2 new pages, 1 read").contains("1 pages could not");
  }

  @Test
  void aRateLimitOnlyDelaysTheRun() {
    searchFinds("https://a.example/1");
    when(filter.judge(any(), any(), any()))
        .thenThrow(new AiProviderException("try again shortly", AiFailure.RATE_LIMITED))
        .thenReturn(keep("A", null, null, false));
    long start = System.nanoTime();
    run();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofMillis(20));
    assertThat(waiting()).containsExactly("A");
    assertThat(city.getLastStatus()).isEqualTo("ok");
  }

  private static String[] pages(int count) {
    return java.util.stream.IntStream.range(0, count)
        .mapToObj(i -> "https://a.example/" + i)
        .toArray(String[]::new);
  }

  @Test
  void aRunStopsAfterFiveFailuresInARow() {
    searchFinds(pages(8));
    when(filter.judge(any(), any(), any())).thenThrow(new IllegalStateException("bad reply"));
    assertThat(runs.run()).isFalse();
    verify(filter, times(5)).judge(any(), any(), any());
  }

  @Test
  void aRunLeavesTheRestForTheNextOne() {
    // 20 results a search at most, so several searches.
    int searchCount = NewsRunService.MAX_PAGES / 20 + 1;
    for (int i = 0; i < searchCount; i++) {
      addSearch("q" + i);
      int from = i * 20;
      List<NewsPage> found =
          java.util.stream.IntStream.range(from, from + 20)
              .mapToObj(n -> page("https://a.example/" + n))
              .toList();
      when(search.search(eq("Testcity q" + i), any(), any())).thenReturn(found);
    }
    when(filter.judge(any(), any(), any()))
        .thenAnswer(call -> answer(NewsVerdict.DROP, Scope.WHOLE_PLACE, null, null, null, false));
    run();
    assertThat(stories.count()).isEqualTo(NewsRunService.MAX_PAGES);
    assertThat(city.getLastNote()).contains("20 pages left for the next run");
    run();
    assertThat(stories.count()).isEqualTo(NewsRunService.MAX_PAGES + 20);
  }

  @Test
  void aRunStopsInTimeForTheServer() {
    searchFinds(pages(3));
    when(filter.judge(any(), any(), any()))
        .thenAnswer(
            call -> {
              clock.now = clock.now.plus(Duration.ofMinutes(13));
              return keep("A", null, null, false);
            });
    run();
    assertThat(city.getLastNote()).contains("3 new pages, 2 read").contains("1 pages left");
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
    assertThat(stories.findCurrent(List.of("#testcity"), LocalDate.now(clock)))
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
    assertThat(city.getLastNewCount()).isZero();

    // The page's own title and the filter's reason are for Ops only.
    assertThatThrownBy(() -> news.approve(dropped.getId(), 1L))
        .hasMessageContaining("write a headline and summary");
    news.edit(
        dropped.getId(),
        new NewsAdminInput.Story(
            dropped.getUrl(),
            "Ring Road shut",
            "Use the flyover.",
            NewsCategory.TRAFFIC,
            "testcity",
            null,
            null,
            null,
            null));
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

  /** The headlines the filter is shown as corrections with the next page. */
  private List<String> taught() {
    found("https://next.example/1", keep("Next", null, null, false));
    ArgumentCaptor<NewsFilter.Context> context = ArgumentCaptor.forClass(NewsFilter.Context.class);
    verify(filter, atLeastOnce()).judge(any(), any(), context.capture());
    return context.getValue().corrections().stream().map(NewsStoryEntity::getHeadline).toList();
  }

  @Test
  void aStoryThatWasPublicTeachesNothingWhenItIsClearedAfterItsUpdate() {
    Long a = found("https://a.example/1", keep("Was public", jan(20), null, false));
    approved("https://a.example/1");
    found("https://b.example/2", keep("Its update", jan(21), a, true));
    approved("https://b.example/2");
    rejected("https://b.example/2", null);
    rejected("https://a.example/1", null);
    rejected("https://a.example/1", "again, by another admin");
    assertThat(taught()).isEmpty();
  }

  @Test
  void aNoteThatOnlySoundsLikeATakeDownStillTeaches() {
    found("https://a.example/1", keep("Never public", jan(20), null, false));
    rejected("https://a.example/1", "Taken down by the publisher");
    assertThat(taught()).containsExactly("Never public");
  }

  @Test
  void aLongNoteOfATakeDownIsCutToFit() {
    found("https://a.example/1", keep("Was public", jan(20), null, false));
    approved("https://a.example/1");
    rejected("https://a.example/1", "x".repeat(500));
    assertThat(story("https://a.example/1").getReviewNote())
        .startsWith("Taken down: x")
        .hasSize(500);
  }

  @Test
  void theFilterLearnsFromRejectedStoriesButNotFromOnesThatWereOver() {
    found("https://a.example/1", keep("Minister's wish", jan(5), null, false));
    found("https://a.example/2", keep("Good but late", LocalDate.of(2026, 12, 30), null, false));
    rejected("https://a.example/1", "only talk");
    clock.now = clock.now.plus(Duration.ofDays(3));
    assertThat(waiting()).isEmpty();
    rejected("https://a.example/2", "too late");
    // Was right, and ended early.
    found("https://a.example/3", keep("Reopened since", jan(20), null, false));
    approved("https://a.example/3");
    rejected("https://a.example/3", "it reopened");
    assertThat(story("https://a.example/3").getReviewNote()).isEqualTo("Taken down: it reopened");
    // Nothing to learn from without a headline, or without a reason.
    found("https://a.example/4", noText());
    rejected("https://a.example/4", "says nothing");
    found("https://a.example/6", keep("Rejected, but why?", null, null, false));
    rejected("https://a.example/6", " ");

    found("https://a.example/5", keep("C", null, null, false));
    ArgumentCaptor<NewsFilter.Context> context = ArgumentCaptor.forClass(NewsFilter.Context.class);
    verify(filter, times(6)).judge(any(), any(), context.capture());
    assertThat(context.getValue().corrections())
        .extracting(NewsStoryEntity::getHeadline)
        .containsExactly("Minister's wish");
  }

  private NewsSetupService setup() {
    return new NewsSetupService(settings, newsLocalities, localities, searches, sources);
  }

  @Test
  void aNewLocalityNeedsNothingButToBeAdded() {
    Locality other = localities.save(locality("Othercity", city.getLocality().getParent()));
    assertThat(setup().availableLocalities())
        .contains(new NewsAdminData.LocalityOption(other.getId(), "#othercity", "Othercity"))
        .extracting(NewsAdminData.LocalityOption::hashtag)
        .doesNotContain("#testcity");

    NewsAdminInput.NewLocality input = new NewsAdminInput.NewLocality(other.getId());
    assertThat(setup().addLocality(input).hashtag()).isEqualTo("#othercity");
    db.flush();
    db.clear();
    assertThat(setup().setup().localities())
        .extracting(NewsAdminData.Locality::hashtag, NewsAdminData.Locality::enabled)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("#othercity", true),
            org.assertj.core.groups.Tuple.tuple("#testcity", true));
    runs.run();
    verify(search).search(eq("Othercity roads"), any(), any());

    assertThatThrownBy(() -> setup().addLocality(input)).hasMessage("#othercity has news already");
    assertThatThrownBy(() -> setup().addLocality(new NewsAdminInput.NewLocality(-1L)))
        .hasMessageContaining("not found");
  }

  @Test
  void theBriefIsTheSameForEveryLocality() {
    setup().updateBrief(new NewsAdminInput.Brief(" Only water "));
    db.flush();
    db.clear();
    assertThat(setup().setup().brief()).isEqualTo("Only water");
    found("https://a.example/1", keep("A", null, null, false));
    ArgumentCaptor<NewsFilter.Context> context = ArgumentCaptor.forClass(NewsFilter.Context.class);
    verify(filter).judge(any(), any(), context.capture());
    assertThat(context.getValue().brief()).isEqualTo("Only water");
  }

  @Test
  void aSettingChangesOnlyWhatItIsSent() {
    NewsSetupService setup = setup();
    Long search =
        setup
            .addSearch(
                new NewsAdminInput.Search(
                    NewsCategory.POWER,
                    "{locality} power",
                    List.of("a.example"),
                    NewsPeriod.DAY,
                    true))
            .id();
    found("https://a.example/1", keep("A", null, null, false));
    Long source = sources.findByKey("a.example").orElseThrow().getId();

    setup.updateLocality(city.getId(), new NewsAdminInput.LocalityChange(false));
    setup.updateSource(source, new NewsAdminInput.SourceChange(null, null, false));
    setup.updateSource(source, new NewsAdminInput.SourceChange(null, true, null));
    setup.updateSearch(search, new NewsAdminInput.SearchChange(null, null, null, null, false));
    setup.updateSearch(
        search,
        new NewsAdminInput.SearchChange(
            NewsCategory.WATER, "{locality} water", null, NewsPeriod.WEEK, null));

    assertThat(reload(city).isEnabled()).isFalse();
    assertThat(sources.findById(source).orElseThrow())
        .returns("a.example", NewsSourceEntity::getName)
        .returns(true, NewsSourceEntity::isOfficial)
        .returns(false, NewsSourceEntity::isShowInApp);
    assertThat(searches.findById(search).orElseThrow())
        .returns(NewsCategory.WATER, NewsSearchEntity::getCategory)
        .returns("{locality} water", NewsSearchEntity::getQuery)
        .returns("a.example", NewsSearchEntity::getSites)
        .returns(NewsPeriod.WEEK, NewsSearchEntity::getPeriod)
        .returns(false, NewsSearchEntity::isEnabled);
    setup.updateSearch(search, new NewsAdminInput.SearchChange(null, null, List.of(), null, null));
    assertThat(searches.findById(search).orElseThrow().getSites()).isNull();
  }

  @Test
  void turningASourceOffHidesItsStoriesButKeepsOthersThatReportIt() {
    Long id = found("https://a.example/1", keep("A", null, null, false));
    approved("https://a.example/1");
    NewsSetupService setup = setup();
    Long source = sources.findByKey("a.example").orElseThrow().getId();
    setup.updateSource(source, new NewsAdminInput.SourceChange("A Paper", null, false));
    db.flush();
    db.clear();
    assertThat(sources.findByKey("a.example").orElseThrow().getName()).isEqualTo("A Paper");
    assertThat(shown()).isEmpty();

    found("https://b.example/2", keep("A too", null, id, false));
    approved("https://a.example/1"); // Ops now saw the second source as well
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

    run();
    verify(search, never()).search(eq("Ring Road shut"), any(), any());

    clock.now = clock.now.plus(Duration.ofDays(3)).plusSeconds(60);
    when(search.search(eq("Ring Road shut"), any(), any()))
        .thenThrow(new SearchException("router0 is down"))
        .thenReturn(List.of());
    run(); // failed, so it stays due
    run();
    run();
    verify(search, times(2)).search(eq("Ring Road shut"), any(), any());
  }

  @Test
  void oldPagesAreNotRead() {
    NewsPage old = new NewsPage("https://a.example/1", "t", "x", true, LocalDate.of(2026, 11, 1));
    when(search.search(any(), any(), any())).thenReturn(List.of(old));
    run();
    verify(filter, never()).judge(any(), any(), any());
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
    NewsAdminInput.Story past =
        new NewsAdminInput.Story(
            "https://paper.example/9",
            "H",
            "S",
            NewsCategory.WATER,
            "testcity",
            null,
            null,
            LocalDate.of(2026, 12, 1),
            null);
    assertThatThrownBy(() -> news.add(past, 1L)).hasMessageContaining("last day has passed");
  }
}
