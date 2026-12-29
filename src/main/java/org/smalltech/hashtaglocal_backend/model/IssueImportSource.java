package org.smalltech.hashtaglocal_backend.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The platform an imported issue came from, with the credit the clients show for it. This is the
 * one place a platform's name, link and licence are kept: web and mobile read them from the API.
 * BLR_PAGES stays so the old blr-pages rows load; the importer can't run it.
 */
@Getter
@RequiredArgsConstructor
public enum IssueImportSource {
  BLR_PAGES("blr-pages", null, null, null, false, false),
  TYG(
      "Track Your Garbage",
      "https://trackyourgarbage.com/open-data/",
      "CC BY 4.0",
      "https://creativecommons.org/licenses/by/4.0/",
      true,
      true),
  BBMP("BBMP Sahaaya", "https://www.smartoneblr.com/BBMPServices.htm", null, null, false, true);

  /** The platform's name, as people know it. */
  private final String label;

  /** Where the data comes from; null when there is no public page. */
  private final String url;

  /** The data's licence, or null when the platform gives none. */
  private final String licence;

  private final String licenceUrl;

  /** Ops uploads this platform's files by hand (BBMP comes from the daily scrape instead). */
  private final boolean canUpload;

  /** The importer can read this platform's files. */
  private final boolean importable;
}
