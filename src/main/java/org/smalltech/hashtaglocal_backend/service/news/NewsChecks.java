package org.smalltech.hashtaglocal_backend.service.news;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.service.news.NewsJudgement.Scope;

/** Rules about the filter's answer that must not depend on the AI. See NEWS_DESIGN.md section 3. */
final class NewsChecks {

  /** This many words in a row from the page count as copied… */
  static final int COPIED_WORDS = 12;

  /** …when at least this many carry meaning; names, dates and times are nobody's own wording. */
  static final int COPIED_ORDINARY_WORDS = 7;

  private NewsChecks() {}

  /**
   * The final decision on a page.
   *
   * @param hashtag the one the story is filed under
   * @param failed what Ops should look at, in plain words; empty when all is well
   */
  record Result(NewsVerdict verdict, String reason, String hashtag, List<String> failed) {}

  /**
   * @param channelHashtag the hashtag of the place as a whole
   * @param isLocality whether the app has a locality with this hashtag
   */
  static Result check(
      NewsJudgement answer,
      NewsPage page,
      NewsSourceEntity source,
      String channelHashtag,
      Predicate<String> isLocality,
      LocalDate today) {
    if (answer.verdict() == NewsVerdict.DROP) {
      return drop(answer.reason(), channelHashtag);
    }
    if (answer.scope() == Scope.ELSEWHERE) {
      return drop("About another place. " + answer.reason(), channelHashtag);
    }
    if (answer.endsOn() != null && answer.endsOn().isBefore(today)) {
      return drop("Already over: it ended on " + answer.endsOn(), channelHashtag);
    }
    String hashtag = channelHashtag;
    if (answer.scope() == Scope.ONE_AREA) {
      hashtag = hashtagOf(answer.area());
      if (hashtag == null || !isLocality.test(hashtag)) {
        return drop(
            "Only about " + (answer.area() == null ? "one neighbourhood" : answer.area()),
            channelHashtag);
      }
    }

    List<String> failed = new ArrayList<>();
    if (answer.headline() == null || answer.summary() == null) {
      failed.add("The headline or summary is missing");
    }
    if (!proofIsInPage(answer.proof(), page.text())) {
      failed.add("The proof was not found in the page");
    }
    if (!page.fullText()) {
      failed.add("Only a short extract of the page was available");
    }
    if (NewsLinks.isSocial(source.getKey()) && !source.isOfficial()) {
      failed.add("Posted by an account that is not marked official");
    }
    if (answer.startsOn() != null
        && answer.endsOn() != null
        && answer.endsOn().isBefore(answer.startsOn())) {
      failed.add("It ends before it starts");
    }
    if (isCopied(answer.summary(), page.text()) || isCopied(answer.headline(), page.text())) {
      failed.add("The wording is too close to the page; write it in our own words");
    }
    NewsVerdict verdict = failed.isEmpty() ? answer.verdict() : NewsVerdict.UNSURE;
    return new Result(verdict, answer.reason(), hashtag, failed);
  }

  private static Result drop(String reason, String hashtag) {
    return new Result(NewsVerdict.DROP, reason.trim(), hashtag, List.of());
  }

  /** "HSR Layout" becomes {@code #hsrlayout}; null when nothing is left. */
  static String hashtagOf(String area) {
    String letters =
        area == null ? "" : area.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    return letters.isEmpty() ? null : "#" + letters;
  }

  /** There is proof, and every quote is in the page (punctuation, case and spacing aside). */
  static boolean proofIsInPage(List<String> proof, String pageText) {
    String page = String.join(" ", words(pageText));
    return !proof.isEmpty()
        && proof.stream()
            // A quote may leave words out: "closed … until Sunday".
            .flatMap(quote -> Arrays.stream(quote.split("\\.{3}|…|\\[…]")))
            .map(part -> String.join(" ", words(part)))
            .filter(part -> !part.isEmpty())
            .allMatch(page::contains);
  }

  static boolean isCopied(String ours, String pageText) {
    if (ours == null) {
      return false;
    }
    String page = " " + String.join(" ", words(pageText)) + " ";
    List<String> words = split(ours).toList();
    for (int i = 0; i + COPIED_WORDS <= words.size(); i++) {
      List<String> run = words.subList(i, i + COPIED_WORDS);
      long ordinary =
          run.stream().filter(w -> w.length() > 3 && Character.isLowerCase(w.charAt(0))).count();
      if (ordinary >= COPIED_ORDINARY_WORDS
          && page.contains(" " + String.join(" ", run).toLowerCase(Locale.ROOT) + " ")) {
        return true;
      }
    }
    return false;
  }

  /** Lower-case words without punctuation; markdown links and emphasis disappear with it. */
  private static List<String> words(String text) {
    return split(text.toLowerCase(Locale.ROOT)).toList();
  }

  private static Stream<String> split(String text) {
    return Arrays.stream(text.split("[^\\p{L}\\p{M}\\p{N}]+")).filter(word -> !word.isEmpty());
  }
}
