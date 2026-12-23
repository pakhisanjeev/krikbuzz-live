package com.krikbuzz.live.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

/**
 * Thread-safe sliding-window rate limiter allowing strictly 5 chat messages per 10 seconds
 * per (userId, matchId).
 */
@Component
public class ChatRateLimiter {

    public static final int MAX_MESSAGES = 5;
    public static final long WINDOW_MS = 10_000L;

    private final ConcurrentHashMap<String, Deque<Long>> buckets = new ConcurrentHashMap<>();
    private volatile LongSupplier clockMs = System::currentTimeMillis;

    public void setClockMs(LongSupplier clockMs) {
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    public boolean tryAcquire(String userId, String matchId) {
        String key = userId + ":" + matchId;
        Deque<Long> timestamps = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        long now = clockMs.getAsLong();
        long cutoff = now - WINDOW_MS;

        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= MAX_MESSAGES) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    public void reset() {
        buckets.clear();
    }
}
