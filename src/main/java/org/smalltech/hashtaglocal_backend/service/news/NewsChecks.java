package org.smalltech.hashtaglocal_backend.service.news;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.service.news.NewsJudgement.Scope;

/** Rules about the filter's answer that must not depend on the AI. See NEWS_DESIGN.md section 3. */
final class NewsChecks {

  /** This many words in a row from the page count as copied… */
  static final int COPIED_WORDS = 12;

  /** …when at least this many carry meaning; names, dates and times are nobody's own wording. */
  static final int COPIED_ORDINARY_WORDS = 7;

  private static final String MONTH =
      "(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|Sept?(?:ember)?"
          + "|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)";

  /** A day in our own text: "3 January", "3rd Jan" or "January 3". */
  private static final Pattern DAY =
      Pattern.compile(
          "\\b(?:(\\d{1,2})(?:st|nd|rd|th)? "
              + MONTH
              + "|"
              + MONTH
              + " (\\d{1,2})(?:st|nd|rd|th)?)\\b");

  private static final List<String> MONTHS =
      List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

  /** "December 30 and 31", "4th, 5th and 6th January": day and month need not touch. */
  private static final int WORDS_BETWEEN_DAY_AND_MONTH = 4;

  static final String EXTRACT_ONLY = "Only a short extract of the page was available";

  private NewsChecks() {}

  /**
   * The final decision on a page.
   *
   * @param hashtag the one the story is about; empty when the area is not named
   * @param failed what Ops should look at, in plain words; empty when all is well
   */
  record Result(NewsVerdict verdict, String reason, String hashtag, List<String> failed) {}

  /**
   * @param ownHashtag the hashtag of the locality the page is read for
   * @param isLocality whether the app has a locality with this hashtag
   * @param hasOwnNews whether that locality has its own news run, which then files the story
   * @param updated the current story that this page has news about, or null
   */
  static Result check(
      NewsJudgement answer,
      NewsPage page,
      NewsSourceEntity source,
      String ownHashtag,
      Predicate<String> isLocality,
      Predicate<String> hasOwnNews,
      NewsStoryEntity updated,
      LocalDate today) {
    boolean oneArea = answer.scope() == Scope.ONE_AREA;
    String hashtag = oneArea ? hashtagOf(answer.area()) : ownHashtag;
    List<String> failed = new ArrayList<>();
    if (!page.fullText()) {
      failed.add(EXTRACT_ONLY);
    }

    String dropReason = dropReason(answer, today);
    if (dropReason == null && oneArea && !hashtag.equals(ownHashtag)) {
      if (hashtag.isEmpty() || !isLocality.test(hashtag)) {
        dropReason = "Only about " + (answer.area() == null ? "one part of it" : answer.area());
      } else if (hasOwnNews.test(hashtag)) {
        dropReason = "Only about " + answer.area() + ", which has its own news";
      }
    }
    if (dropReason != null) {
      if (updated == null) {
        return new Result(NewsVerdict.DROP, dropReason, hashtag, failed);
      }
      // "It has reopened" must reach Ops, or the old story stays in the app.
      failed.add("The filter would leave this out, but it changes a story we have: " + dropReason);
      hashtag = updated.getHashtag();
    }

    if (oneArea && ownHashtag.equals(hashtag) && updated == null) {
      failed.add("It is about one part of " + ownHashtag + ", but which one is not named");
    }
    if (answer.headline() == null || answer.summary() == null) {
      failed.add("The headline or summary is missing");
    }
    if (!proofIsInPage(answer.proof(), page.text())) {
      failed.add("The proof was not found in the page");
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
    inventedDay(answer, page, updated).ifPresent(day -> failed.add("The page does not say " + day));
    NewsVerdict verdict = failed.isEmpty() ? answer.verdict() : NewsVerdict.UNSURE;
    return new Result(verdict, answer.reason(), hashtag, failed);
  }

  private static String dropReason(NewsJudgement answer, LocalDate today) {
    if (answer.verdict() == NewsVerdict.DROP) {
      return answer.reason().trim();
    }
    if (answer.scope() == Scope.ELSEWHERE) {
      return ("About another place. " + answer.reason()).trim();
    }
    if (answer.endsOn() != null && answer.endsOn().isBefore(today)) {
      return "Already over: it ended on " + answer.endsOn();
    }
    return null;
  }

  /** "HSR Layout" becomes {@code #hsrlayout}; empty when there is no name. */
  static String hashtagOf(String area) {
    String letters =
        area == null ? "" : area.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    return letters.isEmpty() ? "" : "#" + letters.substring(0, Math.min(letters.length(), 99));
  }

  /** There is proof, and every quote is in the page (punctuation, case and spacing aside). */
  static boolean proofIsInPage(List<String> proof, String pageText) {
    String page = String.join(" ", words(pageText));
    List<String> parts =
        proof.stream()
            // A quote may leave words out: "closed … until Sunday".
            .flatMap(quote -> Arrays.stream(quote.split("\\.{3}|…|\\[…]")))
            .map(part -> String.join(" ", words(part)))
            .filter(part -> !part.isEmpty())
            .toList();
    return !parts.isEmpty() && parts.stream().allMatch(page::contains);
  }

  /**
   * A day in our headline or summary that is neither in the page nor the first or last day of this
   * story or the one it updates. The AI sometimes gets the month wrong while its own dates are
   * right. Not for pages in other scripts, where we cannot read the months.
   */
  private static Optional<String> inventedDay(
      NewsJudgement answer, NewsPage page, NewsStoryEntity updated) {
    List<String> words = words(page.text());
    if (words.stream().filter(word -> word.matches("[a-z]+")).count() * 2 < words.size()) {
      return Optional.empty();
    }
    List<LocalDate> known = new ArrayList<>();
    known.add(answer.startsOn());
    known.add(answer.endsOn());
    if (updated != null) {
      known.add(updated.getStartsOn());
      known.add(updated.getEndsOn());
    }
    return DAY.matcher(answer.headline() + ". " + answer.summary())
        .results()
        .filter(
            match -> {
              boolean dayFirst = match.group(1) != null;
              int day = Integer.parseInt(match.group(dayFirst ? 1 : 4));
              String name = match.group(dayFirst ? 2 : 3).toLowerCase(Locale.ROOT);
              int month = MONTHS.indexOf(name.substring(0, 3)) + 1;
              return known.stream().noneMatch(date -> isOn(date, day, month))
                  && !mentions(words, day, month);
            })
        .map(MatchResult::group)
        .findFirst();
  }

  private static boolean isOn(LocalDate date, int day, int month) {
    return date != null && date.getDayOfMonth() == day && date.getMonthValue() == month;
  }

  /** "January 3", "3rd Jan", "03.01.2027", "3/1" or "2027-01-03". */
  private static boolean mentions(List<String> words, int day, int month) {
    String monthNumber = "0?" + month;
    for (int i = 0; i < words.size(); i++) {
      if (!words.get(i).matches("0?" + day + "(st|nd|rd|th)?")) {
        continue;
      }
      int from = Math.max(0, i - 1 - WORDS_BETWEEN_DAY_AND_MONTH);
      int to = Math.min(words.size(), i + 2 + WORDS_BETWEEN_DAY_AND_MONTH);
      if (words.subList(from, to).stream().anyMatch(w -> w.startsWith(MONTHS.get(month - 1)))
          || (i + 1 < words.size() && words.get(i + 1).matches(monthNumber))
          || (i > 1
              && words.get(i - 1).matches(monthNumber)
              && words.get(i - 2).matches("20\\d\\d"))) {
        return true;
      }
    }
    return false;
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
