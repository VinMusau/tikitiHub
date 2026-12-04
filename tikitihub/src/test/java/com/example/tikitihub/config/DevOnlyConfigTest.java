package com.example.tikitihub.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * Dev conveniences must not be on by default: they'd ship to production with the default profile.
 */
@SpringBootTest
class DevOnlyConfigTest {

    @Autowired private ApplicationContext context;

    @Test
    void testAccountAutoVerificationDoesNotRunOutsideDevProfile() {
        assertThat(context.getBeansOfType(DataInitializer.class))
                .as("DataInitializer force-verifies hard-coded accounts; dev profile only")
                .isEmpty();
    }

    // The test classpath's application.properties shadows the main one, so read the real files directly.
    // Gradle runs tests with the project directory as the working directory.

    @Test
    void ngrokIsNotEnabledInDefaultProfile() throws IOException {
        Properties main = load("src/main/resources/application.properties");
        assertThat(main.getProperty("ngrok.enabled", "false"))
                .as("ngrok exposes the local server on a public URL; enable it only in application-dev.properties")
                .isNotEqualToIgnoringCase("true");
    }

    @Test
    void ngrokStaysAvailableInDevProfile() throws IOException {
        Properties dev = load("src/main/resources/application-dev.properties");
        assertThat(dev.getProperty("ngrok.enabled")).isEqualTo("true");
    }

    private static Properties load(String path) throws IOException {
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(path)) {
            p.load(in);
        }
        return p;
    }
}
