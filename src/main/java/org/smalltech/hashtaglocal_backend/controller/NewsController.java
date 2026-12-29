package org.smalltech.hashtaglocal_backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.model.NewAPIResponse;
import org.smalltech.hashtaglocal_backend.model.response.NewsListResponseData;
import org.smalltech.hashtaglocal_backend.service.news.NewsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "News", description = "What is happening in a place that changes what residents do.")
@RequiredArgsConstructor
public class NewsController {

  private final NewsService newsService;

  @GetMapping("/api/v1/news")
  @Operation(
      summary = "List news",
      description =
          "Approved stories that have not expired, newest first. A story belongs to one hashtag:"
              + " a neighbourhood's story is not listed under its city. Blank or 'india' for every"
              + " place.")
  public NewAPIResponse<NewsListResponseData> getNews(
      @Parameter(description = "Locality hashtag, with or without '#', e.g. bengaluru")
          @RequestParam(required = false)
          String hashtag) {
    return NewAPIResponse.<NewsListResponseData>builder()
        .data(new NewsListResponseData(newsService.publicStories(hashtag)))
        .build();
  }
}
