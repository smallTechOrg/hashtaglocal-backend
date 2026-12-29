package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsCategory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;

/**
 * The tests' tables come from the entities, so the migration is run here by itself, in its own
 * schema that disappears with the test's transaction.
 */
@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class NewsMigrationTest {

  private static final String COLUMNS =
      "SELECT table_name || '.' || column_name || ' ' || udt_name || ' ' || is_nullable"
          + " FROM information_schema.columns WHERE table_schema = ? AND table_name LIKE 'news\\_%'"
          + " ORDER BY 1";

  @Autowired private JdbcTemplate jdbc;

  @Test
  void createsTheTablesTheEntitiesNeedAndKeepsWhatWasCollected() {
    String tests = jdbc.queryForObject("SELECT current_schema()", String.class);
    jdbc.execute("CREATE SCHEMA news_migration_test");
    jdbc.execute("SET LOCAL search_path TO news_migration_test");
    jdbc.execute("CREATE TABLE localities (id BIGINT PRIMARY KEY, hashtag VARCHAR(255) UNIQUE)");
    jdbc.execute("INSERT INTO localities VALUES (41, '#mysuru'), (42, '#bengaluru')");
    migrate("V19__news.sql", "V20__news_more_searches.sql");
    jdbc.execute(
        "INSERT INTO news_stories (channel_id, source_id, url, hashtag, category, headline,"
            + " summary, show_until, status) SELECT c.id, s.id, 'https://a.example/1',"
            + " '#koramangala', 'WATER', 'H', 'S', '2027-01-01', 'PENDING'"
            + " FROM news_channels c, news_sources s LIMIT 1");
    jdbc.execute(
        "INSERT INTO news_stories (channel_id, source_id, url, hashtag, category, headline,"
            + " summary, show_until, status) SELECT channel_id, source_id, 'https://a.example/2',"
            + " '#gandhinagar', category, headline, summary, show_until, 'DROPPED'"
            + " FROM news_stories");
    jdbc.execute("UPDATE news_channels SET brief = 'Edited by Ops'");
    migrate("V21__news_localities.sql");

    List<String> migrated = jdbc.queryForList(COLUMNS, String.class, "news_migration_test");
    assertThat(migrated).isNotEmpty().isEqualTo(jdbc.queryForList(COLUMNS, String.class, tests));
    assertThat(jdbc.queryForList("SELECT locality_id FROM news_localities", Long.class))
        .containsExactly(42L);
    assertThat(jdbc.queryForList("SELECT DISTINCT locality_id FROM news_stories", Long.class))
        .containsExactly(42L);
    assertThat(jdbc.queryForList("SELECT hashtag FROM news_stories ORDER BY url", String.class))
        .containsExactly("#koramangala", "");
    assertThat(jdbc.queryForList("SELECT query FROM news_searches", String.class))
        .hasSize(17)
        .allMatch(query -> query.startsWith(NewsSearchEntity.LOCALITY + " "));
    assertThat(jdbc.queryForList("SELECT DISTINCT category FROM news_searches", String.class))
        .allSatisfy(NewsCategory::valueOf);
    assertThat(jdbc.queryForList("SELECT brief FROM news_settings", String.class))
        .containsExactly("Edited by Ops");
    assertThat(
            jdbc.queryForObject("SELECT count(*) FROM news_sources WHERE official", Integer.class))
        .isEqualTo(19);
  }

  private void migrate(String... files) {
    jdbc.execute(
        (ConnectionCallback<Void>)
            connection -> {
              for (String file : files) {
                ScriptUtils.executeSqlScript(
                    connection, new ClassPathResource("db/migration/" + file));
              }
              return null;
            });
  }
}
