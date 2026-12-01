// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.security;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class SessionStore {
    private static final long TOUCH_INTERVAL_MILLIS = 5_000;

    public static final class Session {
        private final String id;
        private final String username;
        private final Role role;
        private final String csrfToken;
        private final long createdAt;
        private volatile long lastSeen;

        private Session(String id, String username, Role role, String csrfToken, long createdAt) {
            this.id = id;
            this.username = username;
            this.role = role;
            this.csrfToken = csrfToken;
            this.createdAt = createdAt;
            this.lastSeen = createdAt;
        }

        public String id() { return id; }
        public String username() { return username; }
        public Role role() { return role; }
        public String csrfToken() { return csrfToken; }
        public long createdAt() { return createdAt; }
        public long lastSeen() { return lastSeen; }
    }

    private final Config.Session config;
    private final java.util.function.LongSupplier clock;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public SessionStore(Config.Session config) {
        this(config, System::currentTimeMillis);
    }

    public SessionStore(Config.Session config, java.util.function.LongSupplier clock) {
        this.config = config;
        this.clock = clock;
    }

    public record Created(String token, Session session) {}

    public Created create(String username, Role role) {
        String token = Tokens.randomToken(config.tokenBytes());
        long now = clock.getAsLong();
        Session session = new Session(Tokens.randomToken(16), username, role, Tokens.randomToken(32), now);
        sessions.put(Tokens.hex(Tokens.sha256(token)), session);
        enforceCapacity(now);
        return new Created(token, session);
    }

    public Optional<Session> lookup(String token) {
        if (token == null || token.isBlank() || token.length() > 256) return Optional.empty();
        String key = Tokens.hex(Tokens.sha256(token));
        Session session = sessions.get(key);
        if (session == null) return Optional.empty();
        long now = clock.getAsLong();
        if (expired(session, now)) {
            sessions.remove(key, session);
            return Optional.empty();
        }
        if (now - session.lastSeen > TOUCH_INTERVAL_MILLIS) session.lastSeen = now;
        return Optional.of(session);
    }

    public boolean invalidate(String token) {
        if (token == null) return false;
        return sessions.remove(Tokens.hex(Tokens.sha256(token))) != null;
    }

    public void invalidateUser(String username) {
        sessions.entrySet().removeIf(entry -> entry.getValue().username.equals(username));
    }

    public int size() { return sessions.size(); }

    public void clear() { sessions.clear(); }

    public int sweep() {
        long now = clock.getAsLong();
        int before = sessions.size();
        sessions.entrySet().removeIf(entry -> expired(entry.getValue(), now));
        return before - sessions.size();
    }

    private boolean expired(Session session, long now) {
        long idle = config.idleTimeoutSeconds() * 1000L;
        long lifetime = config.maxLifetimeSeconds() * 1000L;
        return now - session.lastSeen > idle || now - session.createdAt > lifetime;
    }

    private void enforceCapacity(long now) {
        if (sessions.size() <= config.maxSessions()) return;
        sessions.entrySet().stream()
            .sorted(Comparator.comparingLong(entry -> entry.getValue().lastSeen))
            .limit(Math.max(1, sessions.size() - config.maxSessions()))
            .map(Map.Entry::getKey)
            .toList()
            .forEach(sessions::remove);
    }
}
