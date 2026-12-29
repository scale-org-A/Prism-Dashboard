package com.bms.processing.config;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small in-memory fixed-window limiter. State is per application instance, which is sufficient for a
 * single-node deployment; a clustered deployment should enforce limits at the reverse proxy as well.
 */
public class FixedWindowRateLimiter {

    private static final int PRUNE_THRESHOLD = 10_000;

    private record Window(Instant start, int count) {
    }

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    /** @return true if the request is allowed, false if the limit for this window is already reached */
    public boolean tryAcquire(String key, int limit, Duration window, Instant now) {
        if (windows.size() > PRUNE_THRESHOLD) {
            windows.entrySet().removeIf(entry ->
                    !now.isBefore(entry.getValue().start().plus(window)));
        }

        boolean[] allowed = new boolean[1];

        windows.compute(key, (k, current) -> {
            if (current == null || !now.isBefore(current.start().plus(window))) {
                allowed[0] = limit > 0;
                return new Window(now, 1);
            }

            if (current.count() >= limit) {
                allowed[0] = false;
                return current;
            }

            allowed[0] = true;
            return new Window(current.start(), current.count() + 1);
        });

        return allowed[0];
    }
}
