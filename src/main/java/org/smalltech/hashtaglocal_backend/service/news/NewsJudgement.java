package org.smalltech.hashtaglocal_backend.service.news;

import java.time.LocalDate;
import java.util.List;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;

/**
 * The filter's answer about one page.
 *
 * @param area the smaller locality, when {@code scope} is {@link Scope#ONE_AREA}
 * @param proof quotes from the page that support the story
 * @param sameAs the current story this page is also about, or null
 * @param newFacts the page changes something a reader of {@code sameAs} needs to know
 * @param judgedBy the provider and model that answered
 */
record NewsJudgement(
    NewsVerdict verdict,
    String reason,
    Scope scope,
    String area,
    NewsCategory category,
    String headline,
    String summary,
    String place,
    LocalDate startsOn,
    LocalDate endsOn,
    List<String> proof,
    Long sameAs,
    boolean newFacts,
    String judgedBy) {

  /** Whom the story matters to. */
  enum Scope {
    /** The locality as a whole. */
    WHOLE_PLACE,
    /** Mostly one smaller locality inside it. */
    ONE_AREA,
    ELSEWHERE
  }
}
