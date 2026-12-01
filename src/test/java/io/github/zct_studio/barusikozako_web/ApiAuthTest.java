// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiAuthTest extends ApiTestBase {

    @Test
    void loginSetsHardenedCookieAndExposesCsrfToken() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/session",
            "{\"username\":\"admin\",\"password\":\"" + TestEnvironment.PASSWORD + "\"}", null, null);
        assertEquals(200, reply.status());
        String setCookie = reply.header("Set-Cookie");
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("HttpOnly"), setCookie);
        assertTrue(setCookie.contains("SameSite=Strict"), setCookie);
        assertTrue(setCookie.contains("Secure"), setCookie);
        assertTrue(setCookie.contains("Path=/"), setCookie);
        Map<String, Object> body = reply.json();
        assertEquals("admin", body.get("username"));
        assertEquals("admin", body.get("role"));
        assertTrue(((String) body.get("csrfToken")).length() >= 32);
        assertFalse(reply.body().contains(TestEnvironment.PASSWORD));
    }

    @Test
    void wrongPasswordIsRejectedWithoutLeakingWhichFieldFailed() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/session",
            "{\"username\":\"admin\",\"password\":\"definitely-wrong\"}", null, null);
        assertEquals(401, reply.status());
        assertEquals("invalid_credentials", reply.json().get("error") instanceof Map<?, ?> error
            ? error.get("code") : null);
    }

    @Test
    void unknownAccountTakesTheSamePathAsAWrongPassword() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/session",
            "{\"username\":\"ghost\",\"password\":\"definitely-wrong\"}", null, null);
        assertEquals(401, reply.status());
    }

    @Test
    void sessionEndpointWithoutCookieReportsAnonymous() throws Exception {
        TestEnvironment.Reply reply = env.get("/api/v1/session");
        assertEquals(200, reply.status());
        assertEquals(Boolean.FALSE, reply.json().get("authenticated"));
        assertEquals(Boolean.FALSE, reply.json().get("bootstrapRequired"));
    }

    @Test
    void forgedCookieIsUnauthenticated() throws Exception {
        TestEnvironment.Reply reply = env.get("/api/v1/status", "forged-token-value");
        assertEquals(401, reply.status());
    }

    @Test
    void missingCsrfTokenIsForbidden() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}", admin.cookie(), null);
        assertEquals(403, reply.status());
        assertEquals("csrf_failed", errorCode(reply));
    }

    @Test
    void wrongCsrfTokenIsForbidden() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}", admin.cookie(), "nope");
        assertEquals(403, reply.status());
    }

    @Test
    void logoutInvalidatesTheSession() throws Exception {
        assertEquals(204, env.delete("/api/v1/session", admin.cookie(), admin.csrf(), null).status());
        assertEquals(401, env.get("/api/v1/status", admin.cookie()).status());
    }

    @Test
    void crossOriginRequestIsRejected() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf(), Map.of("Origin", "https://evil.example"));
        assertEquals(403, reply.status());
        assertEquals("origin_rejected", errorCode(reply));
    }

    @Test
    void sameOriginRequestIsAccepted() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf(), Map.of("Origin", env.base));
        assertEquals(202, reply.status());
    }

    @Test
    void securityHeadersArePresent() throws Exception {
        TestEnvironment.Reply reply = env.get("/");
        assertEquals(200, reply.status());
        assertTrue(reply.header("Content-Security-Policy").contains("default-src 'self'"));
        assertEquals("nosniff", reply.header("X-Content-Type-Options"));
        assertEquals("DENY", reply.header("X-Frame-Options"));
        assertEquals("no-referrer", reply.header("Referrer-Policy"));
        assertNotNull(reply.header("Strict-Transport-Security"));
    }

    @Test
    void apiResponsesAreNotCacheable() throws Exception {
        TestEnvironment.Reply reply = env.get("/api/v1/status", admin.cookie());
        assertEquals(200, reply.status());
        assertTrue(reply.header("Cache-Control").contains("no-store"));
    }

    @Test
    void passwordChangeInvalidatesSessions() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/password",
            "{\"currentPassword\":\"" + TestEnvironment.PASSWORD + "\","
                + "\"newPassword\":\"Another-Strong-Pass-42\"}", admin.cookie(), admin.csrf());
        assertEquals(204, reply.status());
        assertEquals(401, env.get("/api/v1/status", admin.cookie()).status());
        TestEnvironment.Reply login = env.post("/api/v1/session",
            "{\"username\":\"admin\",\"password\":\"Another-Strong-Pass-42\"}", null, null);
        assertEquals(200, login.status());
    }

    @Test
    void weakNewPasswordIsRejected() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/password",
            "{\"currentPassword\":\"" + TestEnvironment.PASSWORD + "\","
                + "\"newPassword\":\"short\"}", admin.cookie(), admin.csrf());
        assertEquals(400, reply.status());
        assertEquals("password_too_short", errorCode(reply));
        assertEquals(200, env.get("/api/v1/status", admin.cookie()).status());
    }

    @Test
    void bootstrapIsRefusedOnceAnAccountExists() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/bootstrap",
            "{\"token\":\"irrelevant\",\"username\":\"second\",\"password\":\"Another-Strong-Pass-42\"}",
            null, null);
        assertEquals(409, reply.status());
        assertEquals("bootstrap_not_required", errorCode(reply));
    }

    @Test
    void sessionCookieIsNotReturnedTwiceOnPlainRead() throws Exception {
        TestEnvironment.Reply reply = env.get("/api/v1/session", admin.cookie());
        assertEquals(200, reply.status());
        assertNull(reply.header("Set-Cookie"));
        assertEquals("admin", reply.json().get("username"));
    }

    static String errorCode(TestEnvironment.Reply reply) {
        Object error = reply.json().get("error");
        if (error instanceof Map<?, ?> map) return String.valueOf(map.get("code"));
        return null;
    }
}
