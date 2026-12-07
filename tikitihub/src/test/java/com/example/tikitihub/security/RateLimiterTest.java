package com.example.tikitihub.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

class RateLimiterTest {

    /** A clock the test can move forward. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration d) { now = now.plus(d); }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void allowsUpToLimitThenReportsSecondsUntilReset() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(clock);

        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("k", 3, Duration.ofMinutes(1))).isZero();
        }
        clock.advance(Duration.ofSeconds(20));
        assertThat(limiter.tryAcquire("k", 3, Duration.ofMinutes(1))).isEqualTo(40);
    }

    @Test
    void windowResetsAfterItsLength() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(clock);

        limiter.tryAcquire("k", 1, Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire("k", 1, Duration.ofMinutes(1))).isPositive();

        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire("k", 1, Duration.ofMinutes(1))).isZero();
    }

    @Test
    void keysAreIndependent() {
        RateLimiter limiter = new RateLimiter(new MutableClock());

        limiter.tryAcquire("a", 1, Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire("a", 1, Duration.ofMinutes(1))).isPositive();
        assertThat(limiter.tryAcquire("b", 1, Duration.ofMinutes(1))).isZero();
    }

    @Test
    void retryAfterPeeksWithoutRecording() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(clock);

        assertThat(limiter.retryAfter("k", 2)).isZero();
        limiter.tryAcquire("k", 2, Duration.ofMinutes(1));
        assertThat(limiter.retryAfter("k", 2)).isZero();
        assertThat(limiter.retryAfter("k", 2)).isZero();  // peeking didn't count
        limiter.tryAcquire("k", 2, Duration.ofMinutes(1));

        clock.advance(Duration.ofSeconds(15));
        assertThat(limiter.retryAfter("k", 2)).isEqualTo(45);
        clock.advance(Duration.ofSeconds(45));
        assertThat(limiter.retryAfter("k", 2)).isZero();
    }
}
