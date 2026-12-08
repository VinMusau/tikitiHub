package com.example.tikitihub.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.ZoneId;
import java.util.TimeZone;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Event times are wall-clock times at the venue (no zone is stored), so "is this event past?" must be asked in
 * the platform's zone, not whatever zone the server happens to run in (#13). Production hosts usually run UTC.
 */
@SpringBootTest(properties = "app.time-zone=Asia/Tokyo")
class TimeZoneConfigTest {

    private static TimeZone original;

    @BeforeAll
    static void remember() {
        original = TimeZone.getDefault();
    }

    @AfterAll
    static void restore() {
        TimeZone.setDefault(original);
    }

    @Test
    void theApiRunsInTheConfiguredZone() {
        assertThat(ZoneId.systemDefault()).isEqualTo(ZoneId.of("Asia/Tokyo"));
    }

    @Test
    void anUnknownZoneIsRefusedAtStartup() {
        assertThatThrownBy(() -> TimeZoneConfig.zoneOf("Nairobi/Somewhere"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(TimeZoneConfig.zoneOf("Africa/Nairobi")).isEqualTo(ZoneId.of("Africa/Nairobi"));
    }
}
