// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiRateLimitTest extends ApiTestBase {

    private TestEnvironment.Reply attempt(String password) throws Exception {
        return env.post("/api/v1/session", "{\"username\":\"admin\",\"password\":\"" + password + "\"}", null, null);
    }

    @Test
    void attemptsAreLimitedAfterTheConfiguredWindowBudget() throws Exception {
        int maxAttempts = env.config.authentication().rateLimit().maxAttempts();
        for (int i = 0; i < maxAttempts; i++) {
            assertEquals(401, attempt("wrong-" + i).status(), "attempt " + (i + 1) + " should be rejected");
        }
        TestEnvironment.Reply limited = attempt("wrong-final");
        assertEquals(429, limited.status());
        String retryAfter = limited.header("Retry-After");
        assertNotNull(retryAfter);
        assertTrue(Long.parseLong(retryAfter) >= 1);
        assertEquals("rate_limited", ApiAuthTest.errorCode(limited));
    }

    @Test
    void validCredentialsAreStillBlockedWhileTheBucketIsFull() throws Exception {
        int maxAttempts = env.config.authentication().rateLimit().maxAttempts();
        for (int i = 0; i < maxAttempts; i++) attempt("wrong-" + i);
        assertEquals(429, attempt(TestEnvironment.PASSWORD).status());
        // The limit is keyed by source address as well, so switching the account does not help.
        assertEquals(429, env.post("/api/v1/session",
            "{\"username\":\"other\",\"password\":\"whatever-goes-here\"}", null, null).status());
    }

    @Test
    void concurrentLoginsAllSucceedWithoutCorruptingTheSessionTable() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                Callable<Integer> task = () -> {
                    start.await(5, TimeUnit.SECONDS);
                    return env.post("/api/v1/session",
                        "{\"username\":\"admin\",\"password\":\"" + TestEnvironment.PASSWORD + "\"}", null, null)
                        .status();
                };
                futures.add(pool.submit(task));
            }
            start.countDown();
            int ok = 0;
            for (Future<Integer> future : futures) {
                if (future.get(60, TimeUnit.SECONDS) == 200) ok++;
            }
            assertEquals(threads, ok, "every concurrent login with valid credentials should succeed");
            assertTrue(env.sessions.size() <= env.config.authentication().session().maxSessions(),
                "session table must respect its configured capacity");
        } finally {
            pool.shutdownNow();
        }
    }
}
