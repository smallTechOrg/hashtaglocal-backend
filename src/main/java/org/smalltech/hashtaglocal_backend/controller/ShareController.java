package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.config.CustomProperties;
import org.smalltech.hashtaglocal_backend.service.IssueSharePreviewService;
import org.smalltech.hashtaglocal_backend.service.IssueSharePreviewService.Preview;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.util.HtmlUtils;

/**
 * The links people share from the app: {@code /share/issue/{id}}.
 *
 * <p>The website is static (GitHub Pages), so it can't build a preview for an issue reported after
 * its last deploy, and the photo links baked into it expire after an hour. This page is built when
 * the link is fetched instead. Link-preview crawlers (WhatsApp, Facebook, Telegram, X, ...) don't
 * run JavaScript: they read the Open Graph tags here. People's browsers run the script and go
 * straight on to the issue on the website.
 */
@RestController
@RequestMapping("/share")
@Tag(name = "Share", description = "Shared links with link previews")
@RequiredArgsConstructor
public class ShareController {

  private static final MediaType HTML_UTF8 =
      new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);
  private static final CacheControl PAGE_CACHE =
      CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic();
  // Well inside the hour a signed photo link stays valid.
  private static final CacheControl IMAGE_CACHE =
      CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic();

  private static final String SITE_TITLE = "#local - Connect with Your Community on Civic Issues";
  private static final String SITE_DESCRIPTION =
      "Discover and engage with local community issues on #local. A location-based platform"
          + " connecting neighbors to discuss and resolve community challenges together.";

  private final IssueSharePreviewService previewService;
  private final CustomProperties.App appProperties;

  @GetMapping(value = "/issue/{issueId}", produces = MediaType.TEXT_HTML_VALUE)
  @Operation(
      summary = "Shared issue link",
      description =
          "HTML page with the issue's link-preview tags; browsers are sent on to the issue on the"
              + " website. 404 (generic page) for issues that don't exist or aren't public.")
  public ResponseEntity<String> issuePage(@PathVariable long issueId) {
    String apiBase = publicBaseUrl();
    String shareUrl = apiBase + "/share/issue/" + issueId;
    String webUrl = webBaseUrl() + "/issue/index?id=" + issueId;
    Optional<Preview> preview = previewService.preview(issueId);

    String html =
        preview
            .map(
                p ->
                    renderPage(
                        p.title() + " | #local",
                        p.description(),
                        apiBase + "/share/issue/" + issueId + "/image",
                        shareUrl,
                        webUrl,
                        "article"))
            .orElseGet(
                () ->
                    renderPage(
                        SITE_TITLE,
                        SITE_DESCRIPTION,
                        webBaseUrl() + "/logo-green.png",
                        shareUrl,
                        webUrl,
                        "website"));

    return ResponseEntity.status(preview.isPresent() ? HttpStatus.OK : HttpStatus.NOT_FOUND)
        .contentType(HTML_UTF8)
        .cacheControl(PAGE_CACHE)
        .body(html);
  }

  @GetMapping("/issue/{issueId}/image")
  @Operation(
      summary = "Shared issue photo",
      description =
          "Redirects to a freshly signed link to the issue's photo (the site logo if it has none),"
              + " so the preview image never expires.")
  public ResponseEntity<Void> issueImage(@PathVariable long issueId) {
    String target =
        previewService.photoUrl(issueId).orElseGet(() -> webBaseUrl() + "/logo-green.png");
    return ResponseEntity.status(HttpStatus.FOUND)
        .location(URI.create(target))
        .cacheControl(IMAGE_CACHE)
        .build();
  }

  static String renderPage(
      String title,
      String description,
      String imageUrl,
      String shareUrl,
      String webUrl,
      String type) {
    String t = HtmlUtils.htmlEscape(title, "UTF-8");
    String d = HtmlUtils.htmlEscape(description, "UTF-8");
    String image = HtmlUtils.htmlEscape(imageUrl, "UTF-8");
    String share = HtmlUtils.htmlEscape(shareUrl, "UTF-8");
    String web = HtmlUtils.htmlEscape(webUrl, "UTF-8");
    // og:url is this page, not the website: Facebook re-fetches og:url, and the website's page
    // only has the generic tags.
    return """
        <!DOCTYPE html>
        <html lang="en">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>%1$s</title>
        <meta name="description" content="%2$s">
        <meta name="robots" content="noindex, follow">
        <meta property="og:type" content="%6$s">
        <meta property="og:site_name" content="#local">
        <meta property="og:locale" content="en_IN">
        <meta property="og:url" content="%4$s">
        <meta property="og:title" content="%1$s">
        <meta property="og:description" content="%2$s">
        <meta property="og:image" content="%3$s">
        <meta property="og:image:alt" content="%1$s">
        <meta name="twitter:card" content="summary_large_image">
        <meta name="twitter:site" content="@hashtaglocal_">
        <meta name="twitter:title" content="%1$s">
        <meta name="twitter:description" content="%2$s">
        <meta name="twitter:image" content="%3$s">
        <script>window.location.replace("%7$s");</script>
        </head>
        <body>
        <p><a href="%5$s">Open this on #local</a></p>
        </body>
        </html>
        """
        .formatted(t, d, image, share, web, type, jsString(webUrl));
  }

  /** The URL as the inside of a JavaScript string in a script element. */
  private static String jsString(String value) {
    return value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("<", "\\u003C")
        .replace(">", "\\u003E")
        .replace("\n", "")
        .replace("\r", "");
  }

  private String publicBaseUrl() {
    String configured = appProperties.getShare().getPublicBaseUrl();
    if (configured != null && !configured.isBlank()) {
      return stripTrailingSlash(configured.trim());
    }
    // Behind the load balancer the forwarded headers make this https://api.smalltech.in/local.
    return stripTrailingSlash(ServletUriComponentsBuilder.fromCurrentContextPath().toUriString());
  }

  private String webBaseUrl() {
    return stripTrailingSlash(appProperties.getShare().getWebBaseUrl().trim());
  }

  private static String stripTrailingSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}
