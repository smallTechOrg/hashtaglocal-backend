package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.service.news.NewsJudgement.Scope;

class NewsChecksTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 29);
  private static final String TEXT =
      "**Ring Road** will be *closed* between Hebbal and K R Puram from 2 January, the police said."
          + " The work goes on until 15 January.";
  private static final NewsPage PAGE =
      new NewsPage("https://paper.example/1", "Ring Road shut", TEXT, true, TODAY);
  private static final NewsSourceEntity PAPER =
      NewsSourceEntity.builder().key("paper.example").name("Paper").build();

  private NewsVerdict verdict = NewsVerdict.KEEP;
  private Scope scope = Scope.WHOLE_PLACE;
  private String area;
  private String headline = "Ring Road closed";
  private String summary = "Ring Road is shut from Hebbal to K R Puram, 2 to 15 January.";
  private LocalDate startsOn = LocalDate.of(2027, 1, 2);
  private LocalDate endsOn = LocalDate.of(2027, 1, 15);
  private NewsStoryEntity updated;
  private List<String> proof = List.of("Ring Road will be closed between Hebbal and K R Puram");

  private NewsChecks.Result check(NewsPage page, NewsSourceEntity source) {
    NewsJudgement answer =
        new NewsJudgement(
            verdict,
            "Affects many commuters",
            scope,
            area,
            NewsCategory.TRAFFIC,
            headline,
            summary,
            "Ring Road",
            startsOn,
            endsOn,
            proof,
            null,
            false,
            "router0/test");
    return NewsChecks.check(
        answer, page, source, NewsCoverageTest.of(NewsCoverageTest.BENGALURU), updated, TODAY);
  }

  @Test
  void aGoodStoryIsKept() {
    NewsChecks.Result result = check(PAGE, PAPER);
    assertThat(result.verdict()).isEqualTo(NewsVerdict.KEEP);
    assertThat(result.hashtag()).isEqualTo("#bengaluru");
    assertThat(result.failed()).isEmpty();
  }

  @Test
  void proofMustBeInThePage() {
    proof = List.of("Ring Road will be closed for a month");
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.UNSURE);
    for (List<String> nothing : List.of(List.<String>of(), List.of("..."), List.of("“—”"))) {
      proof = nothing;
      assertThat(check(PAGE, PAPER).failed())
          .containsExactly("The proof was not found in the page");
    }
  }

  @Test
  void proofMayLeaveWordsOutAndDifferInPunctuation() {
    proof = List.of("“Ring road will be closed ... from 2 January”", "until 15 January");
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.KEEP);
  }

  @Test
  void proofWorksInOtherScripts() {
    assertThat(
            NewsChecks.proofIsInPage(List.of("ರಸ್ತೆ ಬಂದ್"), "ಬೆಂಗಳೂರು: ರಿಂಗ್ ರಸ್ತೆ ಬಂದ್ ಆಗಲಿದೆ."))
        .isTrue();
    assertThat(NewsChecks.proofIsInPage(List.of("ರಸ್ತೆ ಬಂದ್"), "ಬೆಂಗಳೂರು ಮೆಟ್ರೋ")).isFalse();
  }

  @Test
  void aSocialMediaPostNeedsAnOfficialAccount() {
    NewsSourceEntity account =
        NewsSourceEntity.builder().key("x.com/someone").name("someone on X").build();
    assertThat(check(PAGE, account).verdict()).isEqualTo(NewsVerdict.UNSURE);
    account.setOfficial(true);
    assertThat(check(PAGE, account).verdict()).isEqualTo(NewsVerdict.KEEP);
  }

  @Test
  void aShortExtractIsNotEnough() {
    NewsPage extract = new NewsPage(PAGE.url(), PAGE.title(), TEXT, false, TODAY);
    assertThat(check(extract, PAPER).verdict()).isEqualTo(NewsVerdict.UNSURE);
  }

  @Test
  void copiedWordingIsNotShownAsOurs() {
    String page = "People were told to boil water at home until further notice after a pipe burst.";
    assertThat(
            NewsChecks.isCopied(
                "Boil water at home until further notice after a pipe burst, officials say", page))
        .isFalse(); // eleven words
    assertThat(
            NewsChecks.isCopied(
                "They told people to boil water at home until further notice after a pipe burst",
                page))
        .isTrue();
    summary = "Shops say the ring road will be closed soon.";
    assertThat(check(PAGE, PAPER).failed()).isEmpty();
  }

  @Test
  void aCopiedHeadlineIsNoticedToo() {
    headline =
        "People should boil their water at home until further notice after a pipe burst nearby";
    NewsPage page = new NewsPage(PAGE.url(), PAGE.title(), TEXT + " " + headline, true, TODAY);
    assertThat(check(page, PAPER).failed())
        .containsExactly("The wording is too close to the page; write it in our own words");
  }

  @Test
  void theCityNamedAsANeighbourhoodNeedsALook() {
    scope = Scope.ONE_AREA;
    area = "Bengaluru";
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.UNSURE);
  }

  @Test
  void aDayThePageDoesNotSayIsNoticed() {
    for (String day : List.of("2 February", "2nd February", "February 2", "February 2nd")) {
      summary = "Ring Road is shut from " + day + ".";
      assertThat(check(PAGE, PAPER).failed()).containsExactly("The page does not say " + day);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "January 10 and 11",
        "10th, 11th and 12th January",
        "11.01.2027",
        "11/1",
        "Jan 11",
        "11 jan",
        "2027-01-11"
      })
  void aDayMayBeWrittenInManyWaysInThePage(String inPage) {
    summary = "Ring Road is shut from 2 to 15 January, and one lane opens on 11 January.";
    String apart = " The notice gives one more date for the lane: ";
    NewsPage page = new NewsPage(PAGE.url(), PAGE.title(), TEXT + apart + inPage, true, TODAY);
    assertThat(check(page, PAPER).failed()).isEmpty();
  }

  @Test
  void aNumberBeforeAnotherWordIsNotADay() {
    summary = "Ring Road is shut at 5 junctions, 15 separate sites and 3 markets.";
    assertThat(check(PAGE, PAPER).failed()).isEmpty();
  }

  @Test
  void anUpdateMayKeepADayOfTheOldStory() {
    updated =
        NewsStoryEntity.builder()
            .hashtag("#bengaluru")
            .startsOn(LocalDate.of(2026, 12, 20))
            .endsOn(LocalDate.of(2027, 1, 8))
            .build();
    summary = "Shut since 20 December, Ring Road opens on 15 January instead of 8 January.";
    startsOn = null;
    assertThat(check(PAGE, PAPER).failed()).isEmpty();
  }

  @Test
  void theLastDayNeedNotBeInThePage() {
    startsOn = null;
    endsOn = LocalDate.of(2027, 1, 20);
    summary = "Ring Road is shut until 20 January.";
    assertThat(check(PAGE, PAPER).failed()).isEmpty();
  }

  @Test
  void daysAreNotComparedWithPagesInOtherScripts() {
    proof = List.of("ರಸ್ತೆ ಬಂದ್");
    summary = "Ring Road is shut, and one lane opens on 11 January.";
    NewsPage kannada =
        new NewsPage(PAGE.url(), "t", "ರಿಂಗ್ ರಸ್ತೆ ಬಂದ್, ಜನವರಿ 11ರಂದು ಒಂದು ಪಥ", true, TODAY);
    assertThat(check(kannada, PAPER).failed()).isEmpty();
  }

  @Test
  void namesDatesAndTimesAreNotCopying() {
    String page = "Parking is banned on Queens Road, Cubbon Road and MG Road from 2 pm to 11 pm.";
    assertThat(
            NewsChecks.isCopied(
                "No parking on Queens Road, Cubbon Road and MG Road from 2 pm to 11 pm", page))
        .isFalse();
    assertThat(
            NewsChecks.isCopied(
                "Closed to all vehicles from 8 pm on 31 December to 1 am on 1 January",
                "MG Road will be closed to all vehicles from 8 pm on 31 December to 1 am on 1"
                    + " January."))
        .isFalse();
  }

  @Test
  void whatIsOverIsDropped() {
    startsOn = null;
    endsOn = TODAY.minusDays(1);
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.DROP);
    endsOn = TODAY;
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.KEEP);
  }

  @Test
  void anotherPlaceIsDropped() {
    scope = Scope.ELSEWHERE;
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.DROP);
  }

  @Test
  void aNeighbourhoodStoryNeverGoesUnderTheCity() {
    scope = Scope.ONE_AREA;
    area = "HSR Layout";
    NewsChecks.Result unknown = check(PAGE, PAPER);
    assertThat(unknown.verdict()).isEqualTo(NewsVerdict.DROP);
    assertThat(unknown.reason()).isEqualTo("Only about HSR Layout");
    assertThat(unknown.hashtag()).isEmpty();

    area = "Gandhinagar"; // the city of that name is somewhere else
    assertThat(check(PAGE, PAPER).reason()).isEqualTo("Only about Gandhinagar");
    assertThat(check(PAGE, PAPER).hashtag()).isEmpty();

    area = "Koramangala";
    NewsChecks.Result known = check(PAGE, PAPER);
    assertThat(known.verdict()).isEqualTo(NewsVerdict.KEEP);
    assertThat(known.hashtag()).isEqualTo("#koramangala");

    area = "Indiranagar";
    NewsChecks.Result withOwnNews = check(PAGE, PAPER);
    assertThat(withOwnNews.verdict()).isEqualTo(NewsVerdict.DROP);
    assertThat(withOwnNews.reason())
        .isEqualTo("Only about Indiranagar; the news for #indiranagar covers it");

    for (String notNamed : java.util.Arrays.asList("Bengaluru", null)) {
      area = notNamed;
      assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.UNSURE);
      assertThat(check(PAGE, PAPER).failed())
          .containsExactly("It is about one part of #bengaluru, but which one is not named");
    }
  }

  @Test
  void aDropStaysADropAndUnsureStaysUnsure() {
    verdict = NewsVerdict.DROP;
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.DROP);
    verdict = NewsVerdict.UNSURE;
    assertThat(check(PAGE, PAPER).verdict()).isEqualTo(NewsVerdict.UNSURE);
  }

  @Test
  void datesMustMakeSense() {
    startsOn = LocalDate.of(2027, 2, 1);
    assertThat(check(PAGE, PAPER).failed()).containsExactly("It ends before it starts");
  }
}
