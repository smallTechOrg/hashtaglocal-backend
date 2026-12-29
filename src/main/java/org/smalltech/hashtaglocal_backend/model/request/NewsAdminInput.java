package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;

/** Bodies of {@code /admin/news} requests (snake_case on the wire). */
public final class NewsAdminInput {

  private static final String NOT_BLANK = "(?s).*\\S.*";

  private static final String HAS_LOCALITY = "(?s).*\\{locality}.*";

  private NewsAdminInput() {}

  /**
   * A story as Ops writes it.
   *
   * @param url the page it comes from; needed for a new story, ignored on an edit
   * @param showUntil the last day it is public; empty = the end date, or a week when there is none
   */
  public record Story(
      @Size(max = 2000) String url,
      @NotBlank @Size(max = 160) String headline,
      @NotBlank @Size(max = 500) String summary,
      @NotNull NewsCategory category,
      @NotBlank @Size(max = 100) String hashtag,
      @Size(max = 200) String place,
      LocalDate startsOn,
      LocalDate endsOn,
      LocalDate showUntil) {}

  /** Why a story was rejected. The filter learns from the reason; without one it learns nothing. */
  public record Rejection(@Size(max = 500) String note) {}

  /** What belongs in the news of every locality. */
  public record Brief(@NotBlank @Size(max = 10000) String brief) {}

  public record NewLocality(@NotNull Long localityId) {}

  public record LocalityChange(@NotNull Boolean enabled) {}

  /**
   * A search that runs for every locality.
   *
   * @param category {@code OTHER} for one that looks for several
   * @param query the words to search for, with {@code {locality}} in place of the name
   * @param sites only these sites, e.g. {@code bescom.karnataka.gov.in}; empty = the whole web
   */
  public record Search(
      @NotNull NewsCategory category,
      @NotNull @Pattern(regexp = HAS_LOCALITY, message = "must contain {locality}") @Size(max = 300)
          String query,
      @Size(max = 50) List<@NotBlank @Size(max = 200) String> sites,
      @NotNull NewsPeriod period,
      @NotNull Boolean enabled) {}

  // The changes below hold only the fields to change; null keeps what is stored. A page with old
  // data can then never write it back, for instance show a source again that someone just hid.

  /**
   * @param sites an empty list = the whole web
   */
  public record SearchChange(
      NewsCategory category,
      @Pattern(regexp = HAS_LOCALITY, message = "must contain {locality}") @Size(max = 300)
          String query,
      @Size(max = 50) List<@NotBlank @Size(max = 200) String> sites,
      NewsPeriod period,
      Boolean enabled) {}

  public record SourceChange(
      @Pattern(regexp = NOT_BLANK, message = "must not be blank") @Size(max = 200) String name,
      Boolean official,
      Boolean showInApp) {}
}
