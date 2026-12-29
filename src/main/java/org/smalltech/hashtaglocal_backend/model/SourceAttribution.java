package org.smalltech.hashtaglocal_backend.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The credit for an imported issue: the platform's name and link, and its licence if any. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SourceAttribution {
  private String name;
  private String url;
  private String licence;
  private String licenceUrl;

  /** The credit for a platform, or null for our own issues. */
  public static SourceAttribution of(IssueImportSource source) {
    if (source == null) {
      return null;
    }
    return SourceAttribution.builder()
        .name(source.getLabel())
        .url(source.getUrl())
        .licence(source.getLicence())
        .licenceUrl(source.getLicenceUrl())
        .build();
  }
}
