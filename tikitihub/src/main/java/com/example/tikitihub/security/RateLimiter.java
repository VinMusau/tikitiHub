package com.example.tikitihub.security;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

/**
 * Fixed-window, in-memory rate limiter keyed by arbitrary strings (e.g. "login-ip:1.2.3.4").
 *
 * In-memory means limits are per application instance and reset on restart. That is enough for a
 * single-node deployment; running several instances needs a shared store (e.g. Redis) instead.
 */
@Component
public class RateLimiter {

    /** Above this many tracked keys, expired windows are swept on the next call. */
    private static final int SWEEP_THRESHOLD = 10_000;

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final Clock clock;

    public RateLimiter() {
        this(Clock.systemUTC());
    }

    RateLimiter(Clock clock) {
        this.clock = clock;
    }

    private record Window(long startMillis, long lengthMillis, AtomicInteger count) {
        boolean expiredAt(long now) {
            return now - startMillis >= lengthMillis;
        }
    }

    /**
     * Records one attempt for {@code key}. Returns 0 if it is within {@code limit} attempts per
     * {@code window}, otherwise the number of seconds until the window resets.
     */
    public long tryAcquire(String key, int limit, Duration window) {
        long now = clock.millis();
        long length = window.toMillis();
        Window w = windows.compute(key, (k, current) ->
                current == null || current.expiredAt(now) ? new Window(now, length, new AtomicInteger()) : current);

        if (windows.size() > SWEEP_THRESHOLD) {
            windows.entrySet().removeIf(e -> e.getValue().expiredAt(now));
        }

        if (w.count().incrementAndGet() <= limit) {
            return 0;
        }
        long remainingMillis = w.startMillis() + w.lengthMillis() - now;
        return Math.max(1, (remainingMillis + 999) / 1000);
    }
}
