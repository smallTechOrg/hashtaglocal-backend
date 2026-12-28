package org.smalltech.hashtaglocal_backend.model.response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;

/** What {@code /admin/news} returns (snake_case on the wire). */
public final class NewsAdminData {

  private NewsAdminData() {}

  public record StoryPage(List<Story> stories, long total) {}

  /**
   * @param replaces the older version, public or also waiting, that leaves when this one is
   *     approved
   */
  public record Story(
      Long id,
      String headline,
      String summary,
      NewsCategory category,
      String hashtag,
      String place,
      LocalDate startsOn,
      LocalDate endsOn,
      LocalDate showUntil,
      LocalDate publishedOn,
      NewsStatus status,
      NewsVerdict verdict,
      String reason,
      List<String> checks,
      List<String> proof,
      String url,
      String sourceTitle,
      StorySource source,
      List<NewsListResponseData.Source> otherSources,
      Long duplicateOfId,
      OldVersion replaces,
      String reviewNote,
      Instant reviewedAt,
      String judgedBy,
      Instant createdAt) {

    public static Story from(
        NewsStoryEntity s, List<NewsListResponseData.Source> otherSources, NewsStoryEntity old) {
      return new Story(
          s.getId(),
          s.getHeadline(),
          s.getSummary(),
          s.getCategory(),
          s.getHashtag(),
          s.getPlace(),
          s.getStartsOn(),
          s.getEndsOn(),
          s.getShowUntil(),
          s.getPublishedOn(),
          s.getStatus(),
          s.getVerdict(),
          s.getReason(),
          lines(s.getChecks()),
          lines(s.getProof()),
          s.getUrl(),
          s.getSourceTitle(),
          StorySource.from(s.getSource()),
          otherSources,
          s.getDuplicateOfId(),
          old == null
              ? null
              : new OldVersion(old.getId(), old.getHeadline(), old.getSummary(), old.getEndsOn()),
          s.getReviewNote(),
          s.getReviewedAt(),
          s.getJudgedBy(),
          s.getCreatedAt());
    }

    private static List<String> lines(String text) {
      return text == null ? List.of() : text.lines().toList();
    }
  }

  public record StorySource(Long id, String name, boolean official, boolean showInApp) {
    static StorySource from(NewsSourceEntity s) {
      return new StorySource(s.getId(), s.getName(), s.isOfficial(), s.isShowInApp());
    }
  }

  public record OldVersion(Long id, String headline, String summary, LocalDate endsOn) {}

  public record Channel(
      Long id,
      String hashtag,
      String country,
      String brief,
      boolean enabled,
      Instant lastRunAt,
      String lastStatus,
      String lastNote,
      Integer lastNewCount,
      List<Search> searches) {

    public static Channel from(NewsChannelEntity c, List<NewsSearchEntity> searches) {
      return new Channel(
          c.getId(),
          c.getHashtag(),
          c.getCountry(),
          c.getBrief(),
          c.isEnabled(),
          c.getLastRunAt(),
          c.getLastStatus(),
          c.getLastNote(),
          c.getLastNewCount(),
          searches.stream().map(Search::from).toList());
    }
  }

  public record Search(
      Long id,
      String query,
      List<String> sites,
      NewsPeriod period,
      boolean enabled,
      Instant lastRunAt,
      Integer lastResultCount,
      String lastError) {

    public static Search from(NewsSearchEntity s) {
      return new Search(
          s.getId(),
          s.getQuery(),
          s.siteList(),
          s.getPeriod(),
          s.isEnabled(),
          s.getLastRunAt(),
          s.getLastResultCount(),
          s.getLastError());
    }
  }

  /**
   * @param storyCount its stories that the filter did not drop
   */
  public record Source(
      Long id, String key, String name, boolean official, boolean showInApp, long storyCount) {

    public static Source from(NewsSourceEntity s, long storyCount) {
      return new Source(
          s.getId(), s.getKey(), s.getName(), s.isOfficial(), s.isShowInApp(), storyCount);
    }
  }
}
