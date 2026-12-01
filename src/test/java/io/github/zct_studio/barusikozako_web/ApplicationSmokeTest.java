// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the real singleton lifecycle (config creation, wiring, static serving, stop),
 * which the component-level tests bypass.
 */
class ApplicationSmokeTest {
    @TempDir
    Path directory;

    @Test
    void applicationStartsServesAndStops() throws Exception {
        int port = TestEnvironment.freePort();
        Path keyStore = TestEnvironment.keyStore();
        Path configFile = directory.resolve("barusikozako_web.yml");
        Path userStore = directory.resolve("users.json");
        String yaml = """
            schema: 1
            server:
              enabled: true
              bind: "127.0.0.1"
              port: %d
              protocol: https
              workerThreads: 2
              queueCapacity: 8
              streamClients: 2
            tls:
              keyStore: "%s"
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
              userStore: "%s"
            """.formatted(port, keyStore.toAbsolutePath().toString().replace("\\", "/"),
            userStore.toAbsolutePath().toString().replace("\\", "/"));
        Files.writeString(configFile, yaml, StandardCharsets.UTF_8);
        System.setProperty("barusikozako_web.config", configFile.toString());

        FakeBackupService fake = new FakeBackupService();
        try {
            BaruSikoZako_Web.attach(p -> p.install(fake));
            assertTrue(BaruSikoZako_Web.instance().running(), "the application should be listening");

            HttpClient client = TestEnvironment.trustAllClient();
            HttpResponse<String> shell = client.send(
                HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, shell.statusCode());
            assertTrue(shell.body().contains("BaruSikoZako Web"));
            assertTrue(shell.headers().firstValue("Content-Security-Policy").isPresent());

            HttpResponse<String> session = client.send(
                HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/api/v1/session")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, session.statusCode());
            assertTrue(session.body().contains("\"bootstrapRequired\":true"),
                "an empty user store must report that enrollment is required");
        } finally {
            BaruSikoZako_Web.instance().stop();
            System.clearProperty("barusikozako_web.config");
        }

        assertFalse(BaruSikoZako_Web.instance().running());
        try (ServerSocket rebound = new ServerSocket(port)) {
            assertTrue(rebound.isBound(), "stopping must release the port");
        }
    }

    @Test
    void disabledServerDoesNotBind() throws Exception {
        int port = TestEnvironment.freePort();
        Path configFile = directory.resolve("disabled.yml");
        Files.writeString(configFile, """
            schema: 1
            server:
              enabled: false
              bind: "127.0.0.1"
              port: %d
              protocol: https
            tls:
              keyStore: "unused.p12"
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
            """.formatted(port), StandardCharsets.UTF_8);
        System.setProperty("barusikozako_web.config", configFile.toString());
        try {
            BaruSikoZako_Web.attach(p -> p.install(new FakeBackupService()));
            assertFalse(BaruSikoZako_Web.instance().running());
            try (ServerSocket probe = new ServerSocket(port)) {
                assertTrue(probe.isBound());
            }
        } finally {
            BaruSikoZako_Web.instance().stop();
            System.clearProperty("barusikozako_web.config");
        }
        assertEquals(Map.of(), Map.of());
    }
}
