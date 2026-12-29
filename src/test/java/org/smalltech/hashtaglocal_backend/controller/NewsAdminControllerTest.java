package org.smalltech.hashtaglocal_backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.config.SecurityConfig;
import org.smalltech.hashtaglocal_backend.entity.UserAuthSessionEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.job.NewsJob;
import org.smalltech.hashtaglocal_backend.model.UserRole;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.smalltech.hashtaglocal_backend.model.enums.NewsPeriod;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.model.response.NewsListResponseData;
import org.smalltech.hashtaglocal_backend.repository.UserAuthSessionRepository;
import org.smalltech.hashtaglocal_backend.security.AccessTokenAuthFilter;
import org.smalltech.hashtaglocal_backend.service.news.NewsService;
import org.smalltech.hashtaglocal_backend.service.news.NewsSetupService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Who may call the news endpoints, and what they look like on the wire. */
@WebMvcTest({NewsAdminController.class, NewsController.class})
@Import({SecurityConfig.class, AccessTokenAuthFilter.class})
class NewsAdminControllerTest {

  private static final String STORY =
      """
      {"url":"https://a.example/1","headline":"H","summary":"S","category":"POWER",
       "hashtag":"#bengaluru","starts_on":"2027-01-02"}
      """;

  @Autowired private MockMvc mvc;
  @MockitoBean private NewsService newsService;
  @MockitoBean private NewsSetupService setupService;
  @MockitoBean private NewsJob newsJob;
  @MockitoBean private UserAuthSessionRepository sessions;

  @BeforeEach
  void setUp() {
    signIn("admin", UserRole.ADMIN);
    signIn("user", UserRole.USER);
  }

  private void signIn(String token, UserRole role) {
    UserEntity user = UserEntity.builder().id(5L).username(token).role(role).build();
    when(sessions.findByAccessToken(token))
        .thenReturn(
            Optional.of(
                UserAuthSessionEntity.builder()
                    .user(user)
                    .accessToken(token)
                    .accessTokenExpiryTs(Instant.now().getEpochSecond() + 3600)
                    .build()));
  }

  @Test
  void onlyAdminsMayReview() throws Exception {
    mvc.perform(get("/admin/news/stories")).andExpect(status().isUnauthorized());
    mvc.perform(post("/admin/news/stories/1/approve").header("Authorization", "Bearer user"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/admin/news/localities/7/run").header("Authorization", "Bearer user"))
        .andExpect(status().isForbidden());
    verifyNoInteractions(newsService, setupService, newsJob);
  }

  @Test
  void anyoneMayReadTheNews() throws Exception {
    when(newsService.publicStories("bengaluru"))
        .thenReturn(
            List.of(
                new NewsListResponseData.Story(
                    1L,
                    "Headline",
                    "Summary",
                    NewsCategory.TRAFFIC,
                    null,
                    LocalDate.of(2027, 1, 2),
                    null,
                    null,
                    List.of("#bengaluru", "#india"),
                    List.of(new NewsListResponseData.Source("Paper", "https://a.example/1")))));
    mvc.perform(get("/api/v1/news").param("hashtag", "bengaluru"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.news[0].headline").value("Headline"))
        .andExpect(jsonPath("$.data.news[0].starts_on").value("2027-01-02"))
        .andExpect(jsonPath("$.data.news[0].ends_on").isEmpty())
        .andExpect(jsonPath("$.data.news[0].hashtags[0]").value("#bengaluru"))
        .andExpect(jsonPath("$.data.news[0].sources[0].name").value("Paper"));
  }

  @Test
  void listsPendingStoriesByDefault() throws Exception {
    when(newsService.list(NewsStatus.PENDING, 0, 50))
        .thenReturn(new NewsAdminData.StoryPage(List.of(), 0));
    mvc.perform(get("/admin/news/stories").header("Authorization", "Bearer admin"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(0));
  }

  @Test
  void rejectsWithOrWithoutANote() throws Exception {
    mvc.perform(post("/admin/news/stories/3/reject").header("Authorization", "Bearer admin"))
        .andExpect(status().isOk());
    verify(newsService).reject(3L, null, 5L);
    mvc.perform(
            post("/admin/news/stories/3/reject")
                .header("Authorization", "Bearer admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"note\":\"only talk\"}"))
        .andExpect(status().isOk());
    verify(newsService).reject(3L, "only talk", 5L);
  }

  @Test
  void aStoryNeedsAHeadlineAndAKnownCategory() throws Exception {
    mvc.perform(edit(STORY)).andExpect(status().isOk());
    verify(newsService).edit(eq(3L), any());
    mvc.perform(edit(STORY.replace("\"H\"", "\" \""))).andExpect(status().isBadRequest());
    mvc.perform(edit(STORY.replace("POWER", "SPORT"))).andExpect(status().isBadRequest());
  }

  private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder edit(
      String body) {
    return put("/admin/news/stories/3")
        .header("Authorization", "Bearer admin")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  @Test
  void aRunInProgressIsAConflict() throws Exception {
    when(newsJob.runNow(7L)).thenReturn(false, true);
    when(setupService.locality(7L))
        .thenReturn(
            new NewsAdminData.Locality(
                7L, "#hello", "Hello", true, java.time.Instant.EPOCH, "error", "No credit", 0));
    mvc.perform(post("/admin/news/localities/7/run").header("Authorization", "Bearer admin"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").isNotEmpty());
    mvc.perform(post("/admin/news/localities/7/run").header("Authorization", "Bearer admin"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.last_status").value("error"))
        .andExpect(jsonPath("$.last_note").value("No credit"));
  }

  @Test
  void aSettingThatIsLeftOutArrivesAsUnchanged() throws Exception {
    mvc.perform(settings("/admin/news/sources/3", "{\"show_in_app\": false}"))
        .andExpect(status().isNoContent());
    verify(setupService).updateSource(3L, new NewsAdminInput.SourceChange(null, null, false));

    mvc.perform(settings("/admin/news/localities/3", "{\"enabled\": false}"))
        .andExpect(status().isNoContent());
    verify(setupService).updateLocality(3L, new NewsAdminInput.LocalityChange(false));
  }

  @Test
  void aSearchMustSayWhereTheLocalitysNameGoes() throws Exception {
    String search =
        """
        {"category":"WATER","query":"{locality} water cut","sites":[],"period":"WEEK",
         "enabled":true}
        """;
    mvc.perform(send(post("/admin/news/searches"), search)).andExpect(status().isCreated());
    verify(setupService)
        .addSearch(
            new NewsAdminInput.Search(
                NewsCategory.WATER, "{locality} water cut", List.of(), NewsPeriod.WEEK, true));
    mvc.perform(send(post("/admin/news/searches"), search.replace("{locality}", "Bengaluru")))
        .andExpect(status().isBadRequest());
    mvc.perform(settings("/admin/news/searches/3", "{\"query\": \"water cut\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void theBriefCannotBeEmptied() throws Exception {
    mvc.perform(send(put("/admin/news/brief"), "{\"brief\": \" \"}"))
        .andExpect(status().isBadRequest());
    mvc.perform(send(put("/admin/news/brief"), "{\"brief\": \"Roads\\nand water\"}"))
        .andExpect(status().isNoContent());
    verify(setupService).updateBrief(new NewsAdminInput.Brief("Roads\nand water"));
  }

  private static MockHttpServletRequestBuilder settings(String url, String body) {
    return send(patch(url), body);
  }

  private static MockHttpServletRequestBuilder send(
      MockHttpServletRequestBuilder request, String body) {
    return request
        .header("Authorization", "Bearer admin")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }
}
