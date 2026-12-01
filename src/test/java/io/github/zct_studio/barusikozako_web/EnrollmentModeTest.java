// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * First-run enrollment: a loopback listener can be claimed directly, while a token mode
 * still refuses a request that carries no token.
 */
class EnrollmentModeTest {

    @Test
    void loopbackBindCanBeClaimedWithoutAToken() throws Exception {
        try (TestEnvironment env = TestEnvironment.startUninitialized(new FakeBackupService(),
            Map.of("enrollment", "loopback"))) {
            Map<String, Object> view = env.get("/api/v1/session").json();
            assertEquals(Boolean.TRUE, view.get("bootstrapRequired"));
            assertEquals(Boolean.TRUE, view.get("enrollmentActive"));
            assertEquals(Boolean.FALSE, view.get("enrollmentTokenRequired"));

            TestEnvironment.Reply created = env.post("/api/v1/bootstrap",
                "{\"username\":\"admin\",\"password\":\"" + TestEnvironment.PASSWORD + "\"}", null, null);
            assertEquals(200, created.status());
            assertEquals(Boolean.TRUE, created.json().get("authenticated"));
            assertTrue(created.cookie() != null && !created.cookie().isBlank());
        }
    }

    @Test
    void tokenModeRejectsABootstrapWithoutTheToken() throws Exception {
        try (TestEnvironment env = TestEnvironment.startUninitialized(new FakeBackupService(),
            Map.of("enrollment", "always"))) {
            assertEquals(Boolean.TRUE, env.get("/api/v1/session").json().get("enrollmentTokenRequired"));
            assertEquals(400, env.post("/api/v1/bootstrap",
                "{\"username\":\"admin\",\"password\":\"" + TestEnvironment.PASSWORD + "\"}", null, null).status());
        }
    }

    @Test
    void tokenModeAcceptsThePrintedToken() throws Exception {
        try (TestEnvironment env = TestEnvironment.startUninitialized(new FakeBackupService(),
            Map.of("enrollment", "always"))) {
            String token = env.enrollmentToken().orElseThrow();
            assertEquals(200, env.post("/api/v1/bootstrap",
                "{\"token\":\"" + token + "\",\"username\":\"admin\",\"password\":\""
                    + TestEnvironment.PASSWORD + "\"}", null, null).status());
        }
    }
}
