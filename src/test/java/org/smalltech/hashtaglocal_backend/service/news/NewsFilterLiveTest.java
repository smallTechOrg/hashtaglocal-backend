package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository.Node;
import org.smalltech.hashtaglocal_backend.service.ai.AiClient;
import org.smalltech.hashtaglocal_backend.service.ai.AiProviderException;
import org.smalltech.hashtaglocal_backend.service.ai.OpenAiCompatibleClient;
import org.smalltech.hashtaglocal_backend.service.ai.Router0Properties;
import org.springframework.web.client.RestClient;

/**
 * Measures the filter on {@code news/labelled.yaml} with the real AI (about 70 calls, a few cents).
 * No database needed:
 *
 * <pre>NEWS_FILTER_LIVE=1 ./gradlew test --tests '*NewsFilterLiveTest'</pre>
 *
 * with {@code ROUTER0_API_KEY} (and, to compare models, {@code ROUTER0_MODEL}) in {@code .env} or
 * the environment. The brief is the one from the migration.
 */
@EnabledIfEnvironmentVariable(named = "NEWS_FILTER_LIVE", matches = "1")
class NewsFilterLiveTest {

  private static final double TARGET = 0.9;
  private static final Path MIGRATION =
      Path.of("src/main/resources/db/migration/V21__news_localities.sql");

  private static final Node INDIA = new Node(1L, "#india", "India", null, true);
  private static final Node BENGALURU = new Node(2L, "#bengaluru", "Bengaluru", 1L, true);
  private static final Node KORAMANGALA = new Node(3L, "#koramangala", "Koramangala", 2L, true);

  /** The app's localities, in which Koramangala has its own news. */
  private static final List<Node> IN_THE_APP =
      List.of(
          INDIA,
          BENGALURU,
          KORAMANGALA,
          new Node(4L, "#mysuru", "Mysuru", 1L, false),
          new Node(5L, "#delhi", "Delhi", 1L, false));

  private static Locality locality(Node node) {
    return Locality.builder()
        .id(node.id())
        .hashtag(node.hashtag())
        .name(node.name())
        .parent(
            IN_THE_APP.stream()
                .filter(n -> n.id().equals(node.parentId()))
                .findFirst()
                .map(NewsFilterLiveTest::locality)
                .orElse(null))
        .build();
  }

  private record Answer(
      String name, Map<String, Object> expect, NewsJudgement ai, NewsChecks.Result result) {
    boolean expects(NewsVerdict verdict) {
      return verdict.name().equals(expect.get("verdict"));
    }

    /** The expected facts the answer got wrong. */
    List<String> wrongFacts() {
      List<String> wrong = new ArrayList<>();
      compare(wrong, "starts_on", ai.startsOn());
      compare(wrong, "ends_on", ai.endsOn());
      compare(wrong, "same_as", ai.sameAs());
      compare(wrong, "hashtag", result.hashtag());
      if (ai.sameAs() != null) {
        compare(wrong, "new_facts", ai.newFacts());
      }
      return wrong;
    }

    private void compare(List<String> wrong, String field, Object actual) {
      Object expected = expect.get(field);
      String got = actual == null ? "none" : actual.toString();
      if (expected != null && !expected.toString().equals(got)) {
        wrong.add(field + " is " + got + ", not " + expected);
      }
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void isRightAtLeastNineTimesInTen() throws Exception {
    Map<String, Object> set = load();
    LocalDate today = LocalDate.parse(set.get("today").toString());
    List<NewsStoryEntity> current =
        ((List<Map<String, Object>>) set.get("current"))
            .stream()
                .map(
                    s ->
                        NewsStoryEntity.builder()
                            .id(((Number) s.get("id")).longValue())
                            .hashtag("#bengaluru")
                            .headline(s.get("headline").toString())
                            .summary(s.get("summary").toString())
                            .startsOn(date(s.get("starts_on")))
                            .endsOn(date(s.get("ends_on")))
                            .build())
                .toList();
    String brief = seededBrief();
    NewsFilter filter = filter();

    List<Answer> answers = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
      List<Callable<Answer>> calls = new ArrayList<>();
      for (Map<String, Object> c : (List<Map<String, Object>>) set.get("cases")) {
        Node reader =
            IN_THE_APP.stream()
                .filter(n -> n.name().equals(c.getOrDefault("locality", "Bengaluru")))
                .findFirst()
                .orElseThrow();
        NewsFilter.Context context =
            new NewsFilter.Context(
                new NewsCoverage(
                    NewsLocalityEntity.builder().id(reader.id()).locality(locality(reader)).build(),
                    IN_THE_APP),
                brief,
                today,
                reader == BENGALURU ? current : List.of(),
                List.of());
        calls.add(() -> ask(filter, c, context));
      }
      for (Future<Answer> call : pool.invokeAll(calls)) {
        answers.add(call.get());
      }
    }
    report(answers);

    // Precision: what passes as certain is right. Recall: what matters reaches Ops.
    List<Answer> kept =
        answers.stream().filter(a -> a.result().verdict() == NewsVerdict.KEEP).toList();
    List<Answer> matters = answers.stream().filter(a -> !a.expects(NewsVerdict.DROP)).toList();
    List<Answer> withFacts = kept.stream().filter(a -> a.expects(NewsVerdict.KEEP)).toList();
    double precision = share(kept, a -> a.expects(NewsVerdict.KEEP));
    double recall = share(matters, a -> a.result().verdict() != NewsVerdict.DROP);
    double facts = share(withFacts, a -> a.wrongFacts().isEmpty());
    System.out.printf("precision %.2f  recall %.2f  right facts %.2f%n", precision, recall, facts);
    assertThat(precision).as("precision").isGreaterThanOrEqualTo(TARGET);
    assertThat(recall).as("recall").isGreaterThanOrEqualTo(TARGET);
    assertThat(facts).as("right dates and links to other stories").isGreaterThanOrEqualTo(TARGET);
  }

  private static double share(List<Answer> all, java.util.function.Predicate<Answer> right) {
    return all.isEmpty() ? 0 : (double) all.stream().filter(right).count() / all.size();
  }

  private static Answer ask(NewsFilter filter, Map<String, Object> c, NewsFilter.Context context)
      throws InterruptedException {
    NewsPage page =
        new NewsPage(
            "https://example.com/" + c.get("name").toString().replace(' ', '-'),
            c.get("title").toString(),
            c.get("text").toString(),
            true,
            date(c.get("published")));
    NewsSourceEntity source =
        NewsSourceEntity.builder()
            .key(c.getOrDefault("key", "example.com").toString())
            .name(c.get("source").toString())
            .official(Boolean.TRUE.equals(c.get("official")))
            .build();
    NewsJudgement ai = judge(filter, page, source, context);
    NewsStoryEntity updated =
        context.currentStories().stream()
            .filter(s -> ai.newFacts() && s.getId().equals(ai.sameAs()))
            .findFirst()
            .orElse(null);
    NewsChecks.Result result =
        NewsChecks.check(ai, page, source, context.coverage(), updated, context.today());
    return new Answer(c.get("name").toString(), castMap(c.get("expect")), ai, result);
  }

  /** Waits when router0 says there are too many requests at once. */
  private static NewsJudgement judge(
      NewsFilter filter, NewsPage page, NewsSourceEntity source, NewsFilter.Context context)
      throws InterruptedException {
    for (int attempt = 1; ; attempt++) {
      try {
        return filter.judge(page, source, context);
      } catch (AiProviderException e) {
        if (!e.isTemporary() || attempt == 6) {
          throw e;
        }
        Thread.sleep(attempt * 5000L);
      }
    }
  }

  private static void report(List<Answer> answers) {
    for (Answer a : answers) {
      boolean right =
          a.result().verdict().name().equals(a.expect().get("verdict"))
              && (a.expects(NewsVerdict.DROP) || a.wrongFacts().isEmpty());
      System.out.printf(
          "%-5s %-38s wants %-6s got %-6s %s | %s | %s | %s%n",
          right ? "ok" : "WRONG",
          a.name(),
          a.expect().get("verdict"),
          a.result().verdict(),
          a.expects(NewsVerdict.DROP) ? "" : a.wrongFacts(),
          a.ai().headline(),
          a.ai().summary(),
          a.result().failed().isEmpty() ? a.result().reason() : a.result().failed());
    }
  }

  private static NewsFilter filter() {
    Router0Properties router0 = new Router0Properties();
    router0.setApiKey(System.getenv("ROUTER0_API_KEY"));
    if (System.getenv("ROUTER0_MODEL") != null) {
      router0.setModel(System.getenv("ROUTER0_MODEL"));
    }
    ObjectMapper mapper = new ObjectMapper();
    return new NewsFilter(
        new AiClient(router0, new OpenAiCompatibleClient(RestClient.builder(), mapper)), mapper);
  }

  /** The brief as the migration inserts it, so the test always uses the real one. */
  private static String seededBrief() throws Exception {
    String sql = Files.readString(MIGRATION);
    int from = sql.indexOf('\'', sql.indexOf("INSERT INTO news_settings")) + 1;
    return sql.substring(from, sql.indexOf("')", from)).replace("''", "'");
  }

  private static Map<String, Object> load() throws Exception {
    try (InputStream in = NewsFilterLiveTest.class.getResourceAsStream("/news/labelled.yaml")) {
      return castMap(new YAMLMapper().readValue(in, Map.class));
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value) {
    return (Map<String, Object>) value;
  }

  private static LocalDate date(Object value) {
    return value == null ? null : LocalDate.parse(value.toString());
  }
}
