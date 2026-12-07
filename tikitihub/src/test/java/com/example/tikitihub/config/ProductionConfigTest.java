package com.example.tikitihub.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The default profile is what production runs, so its defaults must be the safe ones. Dev-friendly
 * settings belong in application-dev.properties. Reads the real files: the test classpath's
 * application.properties shadows the main one.
 */
class ProductionConfigTest {

    private static final Pattern PLACEHOLDER_DEFAULT = Pattern.compile("^\\$\\{[^:}]+:(.*)}$");

    @Test
    void schemaIsValidatedNotRewrittenOnStartup() throws IOException {
        assertThat(main().getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(dev().getProperty("spring.jpa.hibernate.ddl-auto"))
                .as("dev builds its schema from the same migrations as production").isEqualTo("validate");
    }

    @Test
    void existingDatabasesAreAdoptedAtTheBaselineNotRebuilt() throws IOException {
        assertThat(main().getProperty("spring.flyway.baseline-on-migrate")).isEqualTo("true");
        assertThat(main().getProperty("spring.flyway.baseline-version")).isEqualTo("1");
        assertThat(main().getProperty("spring.flyway.clean-disabled", "true"))
                .as("clean would drop every table").isEqualTo("true");
    }

    @Test
    void sessionCookieIsHttpsOnlyByDefault() throws IOException {
        assertThat(effective(main().getProperty("app.auth.cookie.secure"))).isEqualTo("true");
        assertThat(dev().getProperty("app.auth.cookie.secure")).as("dev must not turn it off for everyone").isNull();
    }

    @Test
    void databaseConnectionRequiresTls() throws IOException {
        String url = effective(main().getProperty("spring.datasource.url"));
        assertThat(url).doesNotContain("useSSL=false");
        assertThat(url).doesNotContain("allowPublicKeyRetrieval=true");
        assertThat(url).containsAnyOf("sslMode=REQUIRED", "sslMode=VERIFY_CA", "sslMode=VERIFY_IDENTITY");
    }

    @Test
    void corsDefaultIsAnExactOriginNotAWildcard() throws IOException {
        String origins = effective(main().getProperty("app.cors.allowed-origins"));
        assertThat(origins).doesNotContain("*");
    }

    @Test
    void tokenLifetimeDefaultIsAtMostAShift() throws IOException {
        long ms = Long.parseLong(effective(main().getProperty("jwt.expiration-ms")));
        assertThat(Duration.ofMillis(ms)).isLessThanOrEqualTo(Duration.ofHours(8));
    }

    /** The value used when the env var behind a ${VAR:default} placeholder is unset. */
    private static String effective(String value) {
        Matcher m = PLACEHOLDER_DEFAULT.matcher(value);
        return m.matches() ? m.group(1) : value;
    }

    private static Properties main() throws IOException { return load("src/main/resources/application.properties"); }
    private static Properties dev() throws IOException { return load("src/main/resources/application-dev.properties"); }

    private static Properties load(String path) throws IOException {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(path)) {
            p.load(in);
        }
        return p;
    }
}
