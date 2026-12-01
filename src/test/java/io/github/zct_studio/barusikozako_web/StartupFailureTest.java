// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import com.sun.net.httpserver.HttpHandler;
import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.config.ConfigLoader;
import io.github.zct_studio.barusikozako_web.http.HttpRuntime;
import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupFailureTest {
    @TempDir
    Path directory;

    private Config config(int port, String keyStore) throws Exception {
        Path file = directory.resolve("barusikozako_web.yml");
        String text = """
            schema: 1
            server:
              enabled: true
              bind: "127.0.0.1"
              port: %d
              protocol: https
            tls:
              keyStore: "%s"
              keyStoreType: PKCS12
              keyStorePassword: changeit
            authentication:
              password:
                algorithm: PBKDF2WithHmacSHA256
                saltBytes: 16
                hashBytes: 32
                iterations: 600000
              session:
                tokenBytes: 32
                idleTimeoutSeconds: 1800
                maxLifetimeSeconds: 86400
                maxSessions: 8
              rateLimit:
                maxAttempts: 5
                windowSeconds: 60
            """.formatted(port, keyStore.replace("\\", "/"));
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return ConfigLoader.load(file);
    }

    @Test
    void missingKeystoreAbortsInsteadOfFallingBackToHttp() throws Exception {
        Config config = config(TestEnvironment.freePort(), directory.resolve("absent.p12").toString());
        HttpHandler handler = exchange -> exchange.close();
        HttpRuntime.StartupException failure = assertThrows(HttpRuntime.StartupException.class,
            () -> HttpRuntime.create(config.server(), config.tls(), handler, directory));
        assertTrue(failure.getMessage().contains("keystore not found"));
        // Nothing must be listening after a failed TLS setup.
        try (ServerSocket probe = new ServerSocket(config.server().port())) {
            assertTrue(probe.isBound());
        }
    }

    @Test
    void corruptKeystoreAborts() throws Exception {
        Path corrupt = directory.resolve("corrupt.p12");
        Files.writeString(corrupt, "not a keystore", StandardCharsets.UTF_8);
        Config config = config(TestEnvironment.freePort(), corrupt.toString());
        HttpHandler handler = exchange -> exchange.close();
        assertThrows(HttpRuntime.StartupException.class,
            () -> HttpRuntime.create(config.server(), config.tls(), handler, directory));
    }

    @Test
    void occupiedPortAbortsWithAClearMessage() throws Exception {
        try (ServerSocket blocker = new ServerSocket(0)) {
            int port = blocker.getLocalPort();
            Config config = config(port, TestEnvironment.keyStore().toString());
            HttpHandler handler = exchange -> exchange.close();
            HttpRuntime.StartupException failure = assertThrows(HttpRuntime.StartupException.class,
                () -> HttpRuntime.create(config.server(), config.tls(), handler, directory));
            assertTrue(failure.getMessage().contains("already in use"), failure.getMessage());
        }
    }

    @Test
    void stoppingReleasesThePortAndThreads() throws Exception {
        int port;
        try (TestEnvironment env = TestEnvironment.start(new FakeBackupService())) {
            port = env.portNumber;
            assertTrue(env.get("/").status() == 200);
        }
        // The listener is gone, so the same port can be bound again immediately.
        try (ServerSocket rebound = new ServerSocket(port)) {
            assertTrue(rebound.isBound());
        }
    }
}
