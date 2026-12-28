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
      Pattern.compile("(utm_.*|fbclid|gclid|igsh|igshid|ref_src)", Pattern.CASE_INSENSITIVE);

  /** Tracking on social media only; elsewhere they can name the page ("viewtopic.php?t=2"). */
  private static final Pattern SOCIAL_TRACKING =
      Pattern.compile("(s|t|si|ref)", Pattern.CASE_INSENSITIVE);

  /** Not allowed in a link, but browsers accept them and search results contain them. */
  private static final Pattern NEEDS_ESCAPING =
      Pattern.compile("[ \"<>\\\\^`{|}\\[\\]]|%(?![0-9A-Fa-f]{2})");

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
          "home",
          "people",
          "pages",
          "t",
          "profile.php",
          "permalink");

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
      URI uri =
          URI.create(
              NEEDS_ESCAPING
                  .matcher(raw.trim())
                  .replaceAll(m -> "%%%02X".formatted((int) m.group().charAt(0))));
      String scheme = uri.getScheme();
      String host = uri.getHost();
      if (host == null || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
        return Optional.empty();
      }
      boolean social = isSocial(site(host));
      // The raw parts keep their %-escapes, so links with other scripts or spaces stay valid.
      String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceFirst("/+$", "");
      String query =
          uri.getRawQuery() == null
              ? ""
              : Arrays.stream(uri.getRawQuery().split("&"))
                  .filter(p -> !p.isEmpty() && !isTracking(p.split("=", 2)[0], social))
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

  private static boolean isTracking(String parameter, boolean social) {
    return TRACKING.matcher(parameter).matches()
        || (social && SOCIAL_TRACKING.matcher(parameter).matches());
  }

  /** "www.thehindu.com" becomes "thehindu.com", and "old.reddit.com" "reddit.com". */
  private static String site(String host) {
    String site = host.toLowerCase(Locale.ROOT).replaceFirst("^(www|m|mobile|amp|web)\\.", "");
    for (String social : SOCIAL.keySet()) {
      if (site.endsWith("." + social)) {
        site = social;
      }
    }
    return SAME_SITE.getOrDefault(site, site);
  }

  /**
   * {@code thehindu.com} for a website, {@code x.com/blrcitytraffic} for a social media account, or
   * just {@code instagram.com} when the link does not say whose post it is.
   */
  static String sourceKey(String link) {
    URI uri = URI.create(link);
    String site = site(uri.getHost());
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
