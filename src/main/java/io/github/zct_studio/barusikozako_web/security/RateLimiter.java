// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

public final class RateLimiter {
    private static final int MAX_KEYS = 4096;

    private final int maxAttempts;
    private final long windowMillis;
    private final Map<String, Deque<Long>> attempts;

    public RateLimiter(int maxAttempts, int windowSeconds) {
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
        if (windowSeconds < 1) throw new IllegalArgumentException("windowSeconds must be positive");
        this.maxAttempts = maxAttempts;
        this.windowMillis = windowSeconds * 1000L;
        this.attempts = new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> eldest) {
                return size() > MAX_KEYS;
            }
        };
    }

    public record Decision(boolean allowed, long retryAfterSeconds) {
        public static final Decision ALLOWED = new Decision(true, 0);
    }

    public synchronized Decision check(String key) {
        Deque<Long> history = attempts.get(key);
        if (history == null || history.isEmpty()) return Decision.ALLOWED;
        long now = System.currentTimeMillis();
        prune(history, now);
        if (history.size() < maxAttempts) return Decision.ALLOWED;
        long oldest = history.peekFirst();
        long waitMillis = Math.max(1, oldest + windowMillis - now);
        return new Decision(false, (waitMillis + 999) / 1000);
    }

    public synchronized void recordFailure(String key) {
        long now = System.currentTimeMillis();
        Deque<Long> history = attempts.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        prune(history, now);
        if (history.size() >= maxAttempts) history.pollFirst();
        history.addLast(now);
    }

    public synchronized void reset(String key) {
        attempts.remove(key);
    }

    public synchronized int sweep() {
        long now = System.currentTimeMillis();
        int before = attempts.size();
        attempts.entrySet().removeIf(entry -> {
            prune(entry.getValue(), now);
            return entry.getValue().isEmpty();
        });
        return before - attempts.size();
    }

    public synchronized int trackedKeys() { return attempts.size(); }

    private void prune(Deque<Long> history, long now) {
        while (!history.isEmpty() && now - history.peekFirst() >= windowMillis) history.pollFirst();
    }
}
