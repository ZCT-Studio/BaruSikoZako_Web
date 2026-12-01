// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.http.ApiError;
import io.github.zct_studio.barusikozako_web.security.RateLimiter;
import io.github.zct_studio.barusikozako_web.security.Role;
import io.github.zct_studio.barusikozako_web.security.SessionStore;
import io.github.zct_studio.barusikozako_web.web.Confirmations;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityStoresTest {

    private static SessionStore store(long[] clock, int maxSessions) {
        return new SessionStore(new Config.Session(32, 300, 600, maxSessions), () -> clock[0]);
    }

    @Test
    void sessionExpiresAfterIdleTimeout() {
        long[] clock = {1_000_000};
        SessionStore sessions = store(clock, 8);
        SessionStore.Created created = sessions.create("admin", Role.ADMIN);
        assertTrue(sessions.lookup(created.token()).isPresent());
        clock[0] += 301_000;
        assertTrue(sessions.lookup(created.token()).isEmpty());
        assertEquals(0, sessions.size());
    }

    @Test
    void sessionExpiresAtAbsoluteLifetimeEvenWhenActive() {
        long[] clock = {0};
        SessionStore sessions = store(clock, 8);
        SessionStore.Created created = sessions.create("admin", Role.ADMIN);
        for (int i = 0; i < 2; i++) {
            clock[0] += 250_000;
            assertTrue(sessions.lookup(created.token()).isPresent());
        }
        clock[0] += 120_000; // 620s after creation, 120s since the last touch
        assertTrue(sessions.lookup(created.token()).isEmpty());
    }

    @Test
    void forgedAndTamperedTokensAreRejected() {
        long[] clock = {0};
        SessionStore sessions = store(clock, 8);
        SessionStore.Created created = sessions.create("admin", Role.ADMIN);
        assertTrue(sessions.lookup("forged-token").isEmpty());
        String tampered = created.token().substring(0, created.token().length() - 2) + "zz";
        assertTrue(sessions.lookup(tampered).isEmpty());
        assertTrue(sessions.lookup(null).isEmpty());
        assertTrue(sessions.lookup("").isEmpty());
    }

    @Test
    void oldestSessionIsEvictedAtCapacity() {
        long[] clock = {0};
        SessionStore sessions = store(clock, 3);
        SessionStore.Created first = sessions.create("admin", Role.ADMIN);
        clock[0] += 1_000;
        sessions.create("admin", Role.ADMIN);
        clock[0] += 1_000;
        sessions.create("admin", Role.ADMIN);
        clock[0] += 1_000;
        sessions.create("admin", Role.ADMIN);
        assertEquals(3, sessions.size());
        assertTrue(sessions.lookup(first.token()).isEmpty());
    }

    @Test
    void revokingAUserDropsAllTheirSessions() {
        long[] clock = {0};
        SessionStore sessions = store(clock, 8);
        sessions.create("admin", Role.ADMIN);
        sessions.create("admin", Role.ADMIN);
        sessions.create("viewer", Role.VIEWER);
        sessions.invalidateUser("admin");
        assertEquals(1, sessions.size());
    }

    @Test
    void sweeperRemovesExpiredSessions() {
        long[] clock = {0};
        SessionStore sessions = store(clock, 8);
        sessions.create("admin", Role.ADMIN);
        clock[0] += 700_000;
        assertEquals(1, sessions.sweep());
        assertEquals(0, sessions.size());
    }

    @Test
    void rateLimiterBlocksAfterConfiguredFailures() {
        RateLimiter limiter = new RateLimiter(3, 60);
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.check("ip:127.0.0.1").allowed());
            limiter.recordFailure("ip:127.0.0.1");
        }
        RateLimiter.Decision blocked = limiter.check("ip:127.0.0.1");
        assertFalse(blocked.allowed());
        assertTrue(blocked.retryAfterSeconds() >= 1);
        assertTrue(limiter.check("ip:10.0.0.9").allowed(), "other keys stay independent");
        limiter.reset("ip:127.0.0.1");
        assertTrue(limiter.check("ip:127.0.0.1").allowed());
    }

    @Test
    void rateLimiterKeepsBoundedState() {
        RateLimiter limiter = new RateLimiter(5, 60);
        for (int i = 0; i < 6000; i++) limiter.recordFailure("ip:10.0.0." + i);
        assertTrue(limiter.trackedKeys() <= 4096, "key table must stay bounded");
        assertTrue(limiter.sweep() >= 0);
    }

    @Test
    void confirmationIsSingleUseAndBoundToItsRequest() throws Exception {
        Confirmations confirmations = new Confirmations(120);
        String token = confirmations.issue("session-1", "delete", "local", "snap-1", null);
        Confirmations.Entry entry = confirmations.consume(token, "session-1", "delete", "local", "snap-1");
        assertEquals("delete", entry.action());
        ApiError reused = assertThrows(ApiError.class,
            () -> confirmations.consume(token, "session-1", "delete", "local", "snap-1"));
        assertEquals(422, reused.status());

        String second = confirmations.issue("session-1", "restore", "local", "snap-1", "world");
        assertEquals(422, assertThrows(ApiError.class,
            () -> confirmations.consume(second, "session-2", "restore", "local", "snap-1")).status());
        assertEquals(422, assertThrows(ApiError.class,
            () -> confirmations.consume(second, "session-1", "delete", "local", "snap-1")).status());
        assertEquals(422, assertThrows(ApiError.class,
            () -> confirmations.consume(null, "session-1", "restore", "local", "snap-1")).status());
    }

    @Test
    void confirmationExpires() throws Exception {
        Confirmations confirmations = new Confirmations(1);
        String token = confirmations.issue("session-1", "delete", "local", "snap-1", null);
        Thread.sleep(1_200);
        ApiError error = assertThrows(ApiError.class,
            () -> confirmations.consume(token, "session-1", "delete", "local", "snap-1"));
        assertEquals("confirmation_expired", error.code());
    }
}
