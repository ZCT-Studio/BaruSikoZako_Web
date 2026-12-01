// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiRobustnessTest extends ApiTestBase {

    @Test
    void oversizedBodyIsRejectedWith413() throws Exception {
        StringBuilder body = new StringBuilder("{\"mode\":\"FULL\",\"note\":\"");
        body.append("x".repeat(6_000));
        body.append("\"}");
        TestEnvironment.Reply reply = env.post("/api/v1/backups", body.toString(), admin.cookie(), admin.csrf());
        assertEquals(413, reply.status());
        assertEquals("payload_too_large", ApiAuthTest.errorCode(reply));
        assertEquals(0, fake.submitCount);
    }

    @Test
    void malformedJsonIsRejectedWith400() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":", admin.cookie(), admin.csrf());
        assertEquals(400, reply.status());
        assertEquals("invalid_json", ApiAuthTest.errorCode(reply));
    }

    @Test
    void jsonArrayBodyIsRejected() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "[1,2,3]", admin.cookie(), admin.csrf());
        assertEquals(400, reply.status());
    }

    @Test
    void unknownRouteIs404AndWrongMethodIs405() throws Exception {
        assertEquals(404, env.get("/api/v1/unknown", admin.cookie()).status());
        TestEnvironment.Reply wrongMethod = env.get("/api/v1/backups", admin.cookie());
        assertEquals(405, wrongMethod.status());
        assertTrue(wrongMethod.header("Allow").contains("POST"));
    }

    @Test
    void pathTraversalAttemptIsRejected() throws Exception {
        TestEnvironment.Reply reply = env.get("/api/v1/snapshots/%2e%2e/%2e%2e", admin.cookie());
        assertTrue(reply.status() == 400 || reply.status() == 404, "unexpected status " + reply.status());
    }

    @Test
    void unauthenticatedRequestsAreRejected() throws Exception {
        assertEquals(401, env.get("/api/v1/status").status());
        assertEquals(401, env.post("/api/v1/backups", "{}", null, null).status());
    }

    @Test
    void revokedIntegrationReportsServiceUnavailable() throws Exception {
        fake.revoked = true;
        TestEnvironment.Reply reply = env.get("/api/v1/status", admin.cookie());
        assertEquals(503, reply.status());
        assertEquals("backend_unavailable", ApiAuthTest.errorCode(reply));
        assertEquals(503, env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf()).status());
    }

    @Test
    void unexpectedHostFailureIsReportedAsInternalError() throws Exception {
        fake.failQueries = true;
        TestEnvironment.Reply reply = env.get("/api/v1/status", admin.cookie());
        assertEquals(500, reply.status());
        assertEquals("backend_internal", ApiAuthTest.errorCode(reply));
    }

    @Test
    void staticAssetsAreServedWithEtagAndGzip() throws Exception {
        TestEnvironment.Reply shell = env.get("/");
        assertEquals(200, shell.status());
        assertTrue(shell.body().contains("BaruSikoZako Web"));

        HttpRequest request = HttpRequest.newBuilder(URI.create(env.base + "/assets/app.css"))
            .header("Accept-Encoding", "gzip")
            .GET()
            .build();
        HttpResponse<byte[]> response = env.client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());
        assertEquals("gzip", response.headers().firstValue("Content-Encoding").orElse(""));
        String etag = response.headers().firstValue("ETag").orElse(null);
        assertNotNull(etag);

        HttpRequest conditional = HttpRequest.newBuilder(URI.create(env.base + "/assets/app.css"))
            .header("If-None-Match", etag)
            .GET()
            .build();
        assertEquals(304, env.client.send(conditional, HttpResponse.BodyHandlers.ofByteArray()).statusCode());
    }

    @Test
    void unknownAssetIs404WhileUnknownDocumentFallsBackToTheShell() throws Exception {
        assertEquals(404, env.get("/assets/missing.js").status());
        TestEnvironment.Reply document = env.get("/some/client/route");
        assertEquals(200, document.status());
        assertTrue(document.body().contains("BaruSikoZako Web"));
    }

    @Test
    void headRequestHasNoBody() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(env.base + "/")).method("HEAD",
            HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> response = env.client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("", response.body());
    }
}
