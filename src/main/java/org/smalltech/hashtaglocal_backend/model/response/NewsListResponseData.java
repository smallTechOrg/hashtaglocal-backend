package org.smalltech.hashtaglocal_backend.model.response;

import java.time.LocalDate;
import java.util.List;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;

/** {@code GET /api/v1/news} (snake_case on the wire). See NEWS_DESIGN.md section 5. */
public record NewsListResponseData(List<Story> news) {

  /**
   * @param hashtags the story's own hashtag first, then {@code #india}
   * @param sources at least one; the first is the main one
   */
  public record Story(
      Long id,
      String headline,
      String summary,
      NewsCategory category,
      String place,
      LocalDate startsOn,
      LocalDate endsOn,
      LocalDate publishedOn,
      List<String> hashtags,
      List<Source> sources) {}

  public record Source(String name, String url) {}
}
