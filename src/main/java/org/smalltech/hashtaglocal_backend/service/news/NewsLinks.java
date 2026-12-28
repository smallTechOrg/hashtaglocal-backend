package org.smalltech.hashtaglocal_backend.service.news;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Cleans page links, and tells which website or social media account a page belongs to. */
final class NewsLinks {

  private static final int MAX_LENGTH = 2000;

  private static final Pattern TRACKING =
      Pattern.compile(
          "(utm_.*|fbclid|gclid|igsh|igshid|s|t|ref|ref_src)", Pattern.CASE_INSENSITIVE);

  /** Social media sites, where the account matters, not the site. */
  private static final Map<String, String> SOCIAL =
      Map.of(
          "x.com", "X",
          "facebook.com", "Facebook",
          "instagram.com", "Instagram",
          "threads.com", "Threads",
          "youtube.com", "YouTube",
          "linkedin.com", "LinkedIn",
          "reddit.com", "Reddit",
          "t.me", "Telegram");

  private static final Map<String, String> SAME_SITE =
      Map.of("twitter.com", "x.com", "threads.net", "threads.com", "youtu.be", "youtube.com");

  /** First path parts of social media links that are not an account name. */
  private static final List<String> NOT_AN_ACCOUNT =
      List.of(
          "p",
          "reel",
          "reels",
          "tv",
          "stories",
          "explore",
          "i",
          "status",
          "hashtag",
          "search",
          "share",
          "story.php",
          "permalink.php",
          "photo",
          "photo.php",
          "photos",
          "videos",
          "watch",
          "groups",
          "events",
          "posts",
          "feed",
          "pulse",
          "shorts",
          "live",
          "playlist",
          "s",
          "home");

  private NewsLinks() {}

  /**
   * The link without tracking parameters, fragment and closing slash, so the same page always has
   * the same link; it still opens the page. Empty when it is not a usable web link.
   */
  static Optional<String> clean(String raw) {
    if (raw == null) {
      return Optional.empty();
    }
    try {
      URI uri = URI.create(raw.trim());
      String scheme = uri.getScheme();
      String host = uri.getHost();
      if (host == null || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
        return Optional.empty();
      }
      // The raw parts keep their %-escapes, so links with other scripts or spaces stay valid.
      String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceFirst("/+$", "");
      String query =
          uri.getRawQuery() == null
              ? ""
              : Arrays.stream(uri.getRawQuery().split("&"))
                  .filter(p -> !p.isEmpty() && !TRACKING.matcher(p.split("=", 2)[0]).matches())
                  .collect(Collectors.joining("&"));
      String link =
          scheme.toLowerCase(Locale.ROOT)
              + "://"
              + host.toLowerCase(Locale.ROOT)
              + (uri.getPort() == -1 ? "" : ":" + uri.getPort())
              + path
              + (query.isEmpty() ? "" : "?" + query);
      return link.length() > MAX_LENGTH ? Optional.empty() : Optional.of(link);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /**
   * {@code thehindu.com} for a website, {@code x.com/blrcitytraffic} for a social media account, or
   * just {@code instagram.com} when the link does not say whose post it is.
   */
  static String sourceKey(String link) {
    URI uri = URI.create(link);
    String site =
        uri.getHost().toLowerCase(Locale.ROOT).replaceFirst("^(www|m|mobile|amp|web)\\.", "");
    // in.linkedin.com, en-gb.facebook.com, old.reddit.com
    for (String social : SOCIAL.keySet()) {
      if (site.endsWith("." + social)) {
        site = social;
      }
    }
    site = SAME_SITE.getOrDefault(site, site);
    if (!SOCIAL.containsKey(site)) {
      return site;
    }
    String[] parts = uri.getPath() == null ? new String[0] : uri.getPath().split("/");
    String account = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "";
    if (site.equals("reddit.com") && account.equals("r") && parts.length > 2) {
      account = "r/" + parts[2].toLowerCase(Locale.ROOT);
    }
    boolean named = !account.isEmpty() && !NOT_AN_ACCOUNT.contains(account);
    // On YouTube and LinkedIn only some first parts are names.
    if (site.equals("youtube.com") || site.equals("linkedin.com")) {
      named = account.startsWith("@");
    }
    return named ? site + "/" + account : site;
  }

  static boolean isSocial(String sourceKey) {
    return SOCIAL.containsKey(sourceKey.split("/", 2)[0]);
  }

  /** A first name for a new source, which Ops can change: "thehindu.com", "blrairport on X". */
  static String sourceName(String sourceKey) {
    String[] parts = sourceKey.split("/", 2);
    String social = SOCIAL.get(parts[0]);
    if (social == null) {
      return sourceKey;
    }
    return parts.length == 1 ? social : parts[1] + " on " + social;
  }
}
