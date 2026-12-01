// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.http.ApiError;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.util.LinkedHashMap;
import java.util.Map;

public final class Confirmations {
    private static final int MAX_ENTRIES = 256;

    public record Entry(String sessionId, String action, String repositoryId, String snapshotId, String targetId,
                        long expiresAt) {}

    private final long ttlMillis;
    private final Map<String, Entry> entries = new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    public Confirmations(int ttlSeconds) {
        this.ttlMillis = ttlSeconds * 1000L;
    }

    public synchronized String issue(String sessionId, String action, String repositoryId, String snapshotId,
                                     String targetId) {
        String token = Tokens.randomToken(32);
        entries.put(Tokens.hex(Tokens.sha256(token)),
            new Entry(sessionId, action, repositoryId, snapshotId, targetId, System.currentTimeMillis() + ttlMillis));
        return token;
    }

    public synchronized Entry consume(String token, String sessionId, String action, String repositoryId,
                                      String snapshotId) throws ApiError {
        if (token == null || token.isBlank() || token.length() > 128) {
            throw new ApiError(422, "confirmation_required", "This operation needs an explicit confirmation");
        }
        Entry entry = entries.remove(Tokens.hex(Tokens.sha256(token)));
        if (entry == null) {
            throw new ApiError(422, "confirmation_invalid", "Confirmation is missing, used or expired");
        }
        if (entry.expiresAt() < System.currentTimeMillis()) {
            throw new ApiError(422, "confirmation_expired", "Confirmation expired");
        }
        if (!entry.sessionId().equals(sessionId)
            || !entry.action().equals(action)
            || !entry.repositoryId().equals(repositoryId)
            || !entry.snapshotId().equals(snapshotId)) {
            throw new ApiError(422, "confirmation_mismatch", "Confirmation does not match this request");
        }
        return entry;
    }

    public synchronized int sweep() {
        long now = System.currentTimeMillis();
        int before = entries.size();
        entries.entrySet().removeIf(entry -> entry.getValue().expiresAt() < now);
        return before - entries.size();
    }

    public synchronized int size() { return entries.size(); }
}
