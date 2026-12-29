package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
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
  void createsTheTablesTheEntitiesNeedAndTheFirstChannel() {
    String tests = jdbc.queryForObject("SELECT current_schema()", String.class);
    jdbc.execute("CREATE SCHEMA news_migration_test");
    jdbc.execute("SET LOCAL search_path TO news_migration_test");
    jdbc.execute(
        (ConnectionCallback<Void>)
            connection -> {
              for (String file : List.of("V19__news.sql", "V20__news_more_searches.sql")) {
                ScriptUtils.executeSqlScript(
                    connection, new ClassPathResource("db/migration/" + file));
              }
              return null;
            });

    List<String> migrated = jdbc.queryForList(COLUMNS, String.class, "news_migration_test");
    assertThat(migrated).isNotEmpty().isEqualTo(jdbc.queryForList(COLUMNS, String.class, tests));
    assertThat(jdbc.queryForList("SELECT hashtag FROM news_channels", String.class))
        .containsExactly("#bengaluru");
    assertThat(jdbc.queryForObject("SELECT count(*) FROM news_searches", Integer.class))
        .isEqualTo(17);
    assertThat(jdbc.queryForObject("SELECT brief FROM news_channels", String.class))
        .containsOnlyOnce("\n- Elections: ")
        .containsOnlyOnce("\n- Festivals, pilgrimages");
    assertThat(
            jdbc.queryForObject("SELECT count(*) FROM news_sources WHERE official", Integer.class))
        .isEqualTo(19);
  }
}
