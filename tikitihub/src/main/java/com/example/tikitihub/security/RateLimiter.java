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
        return secondsLeft(w, now);
    }

    /**
     * Like {@link #tryAcquire} but records nothing: returns 0 if {@code key} has fewer than {@code limit}
     * attempts in its current window, otherwise the seconds until that window resets. Pair it with
     * {@code tryAcquire} to limit only some outcomes (e.g. failures) while blocking every attempt once over.
     */
    public long retryAfter(String key, int limit) {
        long now = clock.millis();
        Window w = windows.get(key);
        if (w == null || w.expiredAt(now) || w.count().get() < limit) {
            return 0;
        }
        return secondsLeft(w, now);
    }

    /**
     * Gives back one attempt recorded by {@link #tryAcquire}, for an attempt that turned out not to count (e.g. a
     * payment request that never left the server). Does nothing once the window has reset.
     */
    public void release(String key) {
        long now = clock.millis();
        Window w = windows.get(key);
        if (w != null && !w.expiredAt(now)) {
            w.count().updateAndGet(c -> Math.max(0, c - 1));
        }
    }

    private static long secondsLeft(Window w, long now) {
        long remainingMillis = w.startMillis() + w.lengthMillis() - now;
        return Math.max(1, (remainingMillis + 999) / 1000);
    }
}
