package org.smalltech.hashtaglocal_backend.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.smalltech.hashtaglocal_backend.config.CustomProperties;
import org.smalltech.hashtaglocal_backend.service.IssueSharePreviewService;
import org.smalltech.hashtaglocal_backend.service.IssueSharePreviewService.Preview;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@ExtendWith(MockitoExtension.class)
class ShareControllerTest {

  @Mock private IssueSharePreviewService previewService;

  private CustomProperties.App app;
  private ShareController controller;

  @BeforeEach
  void setUp() {
    app = new CustomProperties.App();
    app.getShare().setPublicBaseUrl("https://api.smalltech.in/local/");
    controller = new ShareController(previewService, app);
  }

  @AfterEach
  void clearRequest() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void pageCarriesTheIssuePreviewAndSendsBrowsersToTheWebsite() {
    when(previewService.preview(42))
        .thenReturn(Optional.of(new Preview(42, "Pothole in Koramangala", "Deep pothole.", true)));

    ResponseEntity<String> response = controller.issuePage(42);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getContentType().toString()).startsWith("text/html");
    assertThat(response.getHeaders().getCacheControl()).contains("max-age=300");
    String html = response.getBody();
    assertThat(html)
        .contains("<meta property=\"og:title\" content=\"Pothole in Koramangala | #local\">")
        .contains("<meta property=\"og:description\" content=\"Deep pothole.\">")
        .contains(
            "<meta property=\"og:image\" content=\"https://api.smalltech.in/local/share/issue/42/image\">")
        .contains(
            "<meta property=\"og:url\" content=\"https://api.smalltech.in/local/share/issue/42\">")
        .contains("<meta property=\"og:type\" content=\"article\">")
        .contains("window.location.replace(\"https://local.smalltech.in/issue/index?id=42\")")
        .doesNotContain("http-equiv=\"refresh\""); // crawlers would follow it to the generic page
  }

  @Test
  void issueTextIsEscaped() {
    when(previewService.preview(1))
        .thenReturn(
            Optional.of(
                new Preview(1, "Waste in \"A&B\" <Road>", "<script>alert(1)</script>", false)));

    String html = controller.issuePage(1).getBody();

    assertThat(html)
        .contains("Waste in &quot;A&amp;B&quot; &lt;Road&gt; | #local")
        .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
        .doesNotContain("<script>alert(1)");
  }

  @Test
  void hiddenOrMissingIssueGetsTheGenericPageWith404() {
    when(previewService.preview(9)).thenReturn(Optional.empty());

    ResponseEntity<String> response = controller.issuePage(9);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody())
        .contains("content=\"#local - Connect with Your Community on Civic Issues\"")
        .contains(
            "<meta property=\"og:image\" content=\"https://local.smalltech.in/logo-green.png\">")
        .contains("window.location.replace(\"https://local.smalltech.in/issue/index?id=9\")");
  }

  @Test
  void imageRedirectsToAFreshlySignedPhotoLink() {
    when(previewService.photoUrl(42))
        .thenReturn(Optional.of("https://storage.googleapis.com/b/x?sig=1"));

    ResponseEntity<Void> response = controller.issueImage(42);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
    assertThat(response.getHeaders().getLocation())
        .hasToString("https://storage.googleapis.com/b/x?sig=1");
    assertThat(response.getHeaders().getCacheControl()).contains("max-age=600");
  }

  @Test
  void imageFallsBackToTheLogo() {
    when(previewService.photoUrl(43)).thenReturn(Optional.empty());

    assertThat(controller.issueImage(43).getHeaders().getLocation())
        .hasToString("https://local.smalltech.in/logo-green.png");
  }

  @Test
  void publicAddressComesFromTheRequestWhenNotConfigured() {
    app.getShare().setPublicBaseUrl("");
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/local/share/issue/5");
    request.setScheme("https");
    request.setServerName("api-staging.smalltech.in");
    request.setServerPort(443);
    request.setContextPath("/local");
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    when(previewService.preview(5)).thenReturn(Optional.of(new Preview(5, "Waste #5", "d", false)));

    assertThat(controller.issuePage(5).getBody())
        .contains("content=\"https://api-staging.smalltech.in/local/share/issue/5\"");
  }
}
