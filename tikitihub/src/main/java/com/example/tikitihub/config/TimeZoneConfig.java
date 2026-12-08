package com.example.tikitihub.config;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.TimeZone;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * Event times are stored as wall-clock times at the venue ({@code LocalDateTime}, no zone), so every
 * {@code LocalDateTime.now()} the API compares them with (event status, {@code @Future}, booking and scan
 * times) must be in the same zone. This pins the JVM to the platform's zone instead of the host's, which is
 * usually UTC in production.
 */
@Configuration
public class TimeZoneConfig {

    private static final Logger log = LoggerFactory.getLogger(TimeZoneConfig.class);

    public TimeZoneConfig(@Value("${app.time-zone:Africa/Nairobi}") String zone) {
        ZoneId zoneId = zoneOf(zone);
        TimeZone.setDefault(TimeZone.getTimeZone(zoneId));
        log.info("Event times use time zone {}", zoneId);
    }

    static ZoneId zoneOf(String zone) {
        try {
            return ZoneId.of(zone.trim());
        } catch (DateTimeException e) {
            throw new IllegalStateException("app.time-zone '" + zone + "' is not a valid time zone id (e.g. Africa/Nairobi)", e);
        }
    }
}
