package com.example.tikitihub.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Tests run on the schema the migrations build, and Hibernate only validates it. So a test context that
 * starts proves the migrations match the entities; an entity change without a migration fails here.
 */
@SpringBootTest
class MigrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private Environment env;

    @Test
    void schemaComesFromFlywayNotHibernate() {
        assertThat(env.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");

        List<Map<String, Object>> applied = jdbc.queryForList(
                "SELECT \"version\", \"success\" FROM \"flyway_schema_history\" WHERE \"version\" IS NOT NULL ORDER BY \"installed_rank\"");
        assertThat(applied).isNotEmpty();
        assertThat(applied.get(0).get("version")).isEqualTo("1");
        assertThat(applied).allSatisfy(row -> assertThat(row.get("success")).isEqualTo(true));
    }
}
