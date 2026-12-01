// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.port.BackupPort;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class Idempotency {
    private static final int MAX_ENTRIES = 512;

    private record Entry(BackupPort.SubmitOutcome outcome, long expiresAt) {}

    private final long ttlMillis;
    private final Map<String, Entry> entries = new LinkedHashMap<>(128, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    public Idempotency(int ttlSeconds) {
        this.ttlMillis = ttlSeconds * 1000L;
    }

    public synchronized Optional<BackupPort.SubmitOutcome> lookup(String scope, String key) {
        if (key == null || key.isBlank()) return Optional.empty();
        Entry entry = entries.get(scope + '\u0000' + key);
        if (entry == null) return Optional.empty();
        if (entry.expiresAt() < System.currentTimeMillis()) {
            entries.remove(scope + '\u0000' + key);
            return Optional.empty();
        }
        return Optional.of(entry.outcome());
    }

    public synchronized void store(String scope, String key, BackupPort.SubmitOutcome outcome) {
        if (key == null || key.isBlank() || key.length() > 128) return;
        entries.put(scope + '\u0000' + key,
            new Entry(outcome, System.currentTimeMillis() + ttlMillis));
    }

    public synchronized int sweep() {
        long now = System.currentTimeMillis();
        int before = entries.size();
        entries.entrySet().removeIf(entry -> entry.getValue().expiresAt() < now);
        return before - entries.size();
    }

    public synchronized int size() { return entries.size(); }
}
