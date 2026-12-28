package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class NewsLinksTest {

  @ParameterizedTest
  @CsvSource({
    "https://WWW.TheHindu.com/news/a1.ece/?utm_source=x&id=7#top,"
        + " https://www.thehindu.com/news/a1.ece?id=7",
    "https://x.com/blrcitytraffic/status/1?s=20&t=abc, https://x.com/blrcitytraffic/status/1",
    "https://example.com/?p=123, https://example.com?p=123",
    "https://forum.example/viewtopic.php?t=2&s=1, https://forum.example/viewtopic.php?t=2&s=1",
    "https://paper.example/save-50%-now, https://paper.example/save-50%25-now",
    "https://paper.example/a|b [live] x, https://paper.example/a%7Cb%20%5Blive%5D%20x",
    "https://example.com/%E0%B2%AC%E0%B3%86?q=a%26b, https://example.com/%E0%B2%AC%E0%B3%86?q=a%26b",
  })
  void theSamePageAlwaysHasTheSameLink(String raw, String clean) {
    assertThat(NewsLinks.clean(raw)).contains(clean);
  }

  @ParameterizedTest
  @ValueSource(strings = {"javascript:alert(1)", "ftp://a.com/x", "not a link", "/news/1", ""})
  void onlyWebLinksAreUsable(String raw) {
    assertThat(NewsLinks.clean(raw)).isEmpty();
  }

  @Test
  void aMissingOrEndlessLinkIsNotUsable() {
    assertThat(NewsLinks.clean(null)).isEmpty();
    assertThat(NewsLinks.clean("https://a.com/" + "x".repeat(2000))).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "https://www.thehindu.com/news/a1.ece, thehindu.com",
    "https://m.example.in/a, example.in",
    "https://bescom.karnataka.gov.in/page, bescom.karnataka.gov.in",
    "https://x.com/BlrCityTraffic/status/1, x.com/blrcitytraffic",
    "https://twitter.com/BlrCityTraffic/status/1, x.com/blrcitytraffic",
    "https://x.com/i/status/1, x.com",
    "https://www.facebook.com/BLRAirport/posts/1, facebook.com/blrairport",
    "https://m.facebook.com/story.php?id=1, facebook.com",
    "https://www.facebook.com/people/Someone/1000, facebook.com",
    "https://www.facebook.com/profile.php?id=1, facebook.com",
    "https://www.facebook.com/pages/Someone/123, facebook.com",
    "https://www.threads.com/t/abc, threads.com",
    "https://www.instagram.com/reel/abc, instagram.com",
    "https://www.instagram.com/bescom/p/abc, instagram.com/bescom",
    "https://www.youtube.com/watch?v=1, youtube.com",
    "https://www.youtube.com/@news/videos, youtube.com/@news",
    "https://in.linkedin.com/posts/someone_x, linkedin.com",
    "https://www.reddit.com/r/bangalore/comments/1, reddit.com/r/bangalore",
    "https://notfacebook.com/a, notfacebook.com",
  })
  void theSourceIsTheWebsiteOrTheAccount(String link, String key) {
    assertThat(NewsLinks.sourceKey(link)).isEqualTo(key);
  }

  @Test
  void knowsSocialMediaAndNamesNewSources() {
    assertThat(NewsLinks.isSocial("x.com/blrairport")).isTrue();
    assertThat(NewsLinks.isSocial("instagram.com")).isTrue();
    assertThat(NewsLinks.isSocial("thehindu.com")).isFalse();
    assertThat(NewsLinks.sourceName("x.com/blrairport")).isEqualTo("blrairport on X");
    assertThat(NewsLinks.sourceName("instagram.com")).isEqualTo("Instagram");
    assertThat(NewsLinks.sourceName("thehindu.com")).isEqualTo("thehindu.com");
  }
}
