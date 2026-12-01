// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.security.PasswordHasher;
import io.github.zct_studio.barusikozako_web.security.PasswordRecord;
import io.github.zct_studio.barusikozako_web.security.Role;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiBackupTest extends ApiTestBase {

    @Test
    void snapshotListAndDetail() throws Exception {
        TestEnvironment.Reply list = env.get("/api/v1/snapshots?limit=4", admin.cookie());
        assertEquals(200, list.status());
        List<?> items = (List<?>) list.json().get("items");
        assertEquals(4, items.size());
        assertNotNull(list.json().get("next"), "a full page must expose a cursor");

        Map<?, ?> first = (Map<?, ?>) items.get(0);
        String id = String.valueOf(first.get("id"));
        TestEnvironment.Reply detail = env.get("/api/v1/snapshots/local/" + id, admin.cookie());
        assertEquals(200, detail.status());
        Map<?, ?> snapshot = (Map<?, ?>) detail.json().get("snapshot");
        assertEquals(id, snapshot.get("id"));
        assertNotNull(snapshot.get("trigger"));

        assertEquals(404, env.get("/api/v1/snapshots/local/absent", admin.cookie()).status());
    }

    @Test
    void cursorPaginationWalksTheWholePageSet() throws Exception {
        String cursor = null;
        int seen = 0;
        for (int page = 0; page < 5; page++) {
            String path = "/api/v1/snapshots?limit=2" + (cursor == null ? "" : "&cursor=" + cursor);
            TestEnvironment.Reply reply = env.get(path, admin.cookie());
            assertEquals(200, reply.status());
            seen += ((List<?>) reply.json().get("items")).size();
            cursor = (String) reply.json().get("next");
            if (cursor == null) break;
        }
        assertEquals(6, seen);
    }

    @Test
    void createBackupCarriesModeNoteAndOperator() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/backups",
            "{\"mode\":\"FULL\",\"note\":\"nightly\"}", admin.cookie(), admin.csrf());
        assertEquals(202, reply.status());
        assertTrue((Boolean) reply.json().get("accepted"));
        Map<String, Object> summary = fake.lastRequestSummary();
        assertEquals("BACKUP", summary.get("kind"));
        assertEquals("FULL", summary.get("mode"));
        assertEquals("world", summary.get("source"));
        assertEquals("nightly", summary.get("reason"));
        assertEquals("web:admin", summary.get("operator"));
        assertEquals("fake:1", reply.json().get("taskId"));
    }

    @Test
    void differentialRequiresABaseline() throws Exception {
        TestEnvironment.Reply rejected = env.post("/api/v1/backups",
            "{\"mode\":\"DIFFERENTIAL\"}", admin.cookie(), admin.csrf());
        assertEquals(400, rejected.status());

        TestEnvironment.Reply accepted = env.post("/api/v1/backups",
            "{\"mode\":\"DIFFERENTIAL\",\"baseline\":\"snap-2\"}", admin.cookie(), admin.csrf());
        assertEquals(202, accepted.status());
        assertEquals("snap-2", fake.lastRequestSummary().get("baseline"));
    }

    @Test
    void idempotencyKeyReturnsTheOriginalTask() throws Exception {
        Map<String, String> headers = Map.of("Idempotency-Key", "backup-42");
        TestEnvironment.Reply first = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf(), headers);
        TestEnvironment.Reply second = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf(), headers);
        assertEquals(202, first.status());
        assertEquals(202, second.status());
        assertEquals(first.json().get("taskId"), second.json().get("taskId"));
        assertEquals(Boolean.TRUE, second.json().get("duplicate"));
        assertEquals(1, fake.submitCount);
    }

    @Test
    void occupiedRepositoryReturnsConflict() throws Exception {
        fake.repositoryBusy = true;
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf());
        assertEquals(409, reply.status());
        assertEquals("task_conflict", ApiAuthTest.errorCode(reply));
    }

    @Test
    void hostRejectionSurfacesAsAuthorizationHint() throws Exception {
        fake.nextRejection = io.github.zct_studio.barusikozako.api.BackupService.Rejection.NOT_AUTHORIZED;
        TestEnvironment.Reply reply = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            admin.cookie(), admin.csrf());
        assertEquals(403, reply.status());
        assertEquals("integration_not_authorized", ApiAuthTest.errorCode(reply));
    }

    @Test
    void verifyUsesTheRequestedLevel() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/snapshots/local/snap-1/verify",
            "{\"level\":\"QUICK\"}", admin.cookie(), admin.csrf());
        assertEquals(202, reply.status());
        assertEquals("VERIFY", fake.lastRequestSummary().get("kind"));
        assertEquals("QUICK", fake.lastRequestSummary().get("level"));
    }

    @Test
    void deleteNeedsAConfirmationToken() throws Exception {
        assertEquals(422, env.delete("/api/v1/snapshots/local/snap-1", admin.cookie(), admin.csrf(), null).status());

        TestEnvironment.Reply confirmation = env.post("/api/v1/confirmations",
            "{\"action\":\"delete\",\"repositoryId\":\"local\",\"snapshotId\":\"snap-1\"}",
            admin.cookie(), admin.csrf());
        assertEquals(200, confirmation.status());
        String token = (String) confirmation.json().get("token");

        TestEnvironment.Reply deleted = env.delete("/api/v1/snapshots/local/snap-1",
            admin.cookie(), admin.csrf(), token);
        assertEquals(202, deleted.status());
        assertEquals("DELETE", fake.lastRequestSummary().get("kind"));

        // The token is single use.
        assertEquals(422, env.delete("/api/v1/snapshots/local/snap-1", admin.cookie(), admin.csrf(), token).status());
    }

    @Test
    void confirmationIsBoundToTheIssuingSession() throws Exception {
        TestEnvironment.Reply confirmation = env.post("/api/v1/confirmations",
            "{\"action\":\"delete\",\"repositoryId\":\"local\",\"snapshotId\":\"snap-1\"}",
            admin.cookie(), admin.csrf());
        String token = (String) confirmation.json().get("token");
        TestEnvironment.Auth other = env.login(TestEnvironment.ADMIN, TestEnvironment.PASSWORD);
        assertEquals(422, env.delete("/api/v1/snapshots/local/snap-1", other.cookie(), other.csrf(), token).status());
    }

    @Test
    void restoreCarriesTheTargetAndIsQueued() throws Exception {
        TestEnvironment.Reply confirmation = env.post("/api/v1/confirmations",
            "{\"action\":\"restore\",\"repositoryId\":\"local\",\"snapshotId\":\"snap-2\",\"targetId\":\"world\"}",
            admin.cookie(), admin.csrf());
        assertEquals(200, confirmation.status());
        String token = (String) confirmation.json().get("token");

        TestEnvironment.Reply reply = env.post("/api/v1/snapshots/local/snap-2/restore",
            "{\"targetId\":\"world\"}", admin.cookie(), admin.csrf(),
            Map.of("X-Confirm-Token", token));
        assertEquals(202, reply.status());
        assertEquals("RESTORE", fake.lastRequestSummary().get("kind"));
        assertEquals("world", fake.lastRequestSummary().get("target"));
    }

    @Test
    void restoreConfirmationIsSingleUse() throws Exception {
        TestEnvironment.Reply confirmation = env.post("/api/v1/confirmations",
            "{\"action\":\"restore\",\"repositoryId\":\"local\",\"snapshotId\":\"snap-3\"}",
            admin.cookie(), admin.csrf());
        String token = (String) confirmation.json().get("token");
        assertEquals(202, env.post("/api/v1/snapshots/local/snap-3/restore", "{}",
            admin.cookie(), admin.csrf(), Map.of("X-Confirm-Token", token)).status());
        assertEquals(422, env.post("/api/v1/snapshots/local/snap-3/restore", "{}",
            admin.cookie(), admin.csrf(), Map.of("X-Confirm-Token", token)).status());
    }

    @Test
    void readOnlyUserStoreIsReportedAsStorageFailure() throws Exception {
        java.nio.file.Path store = env.users.file();
        try {
            java.nio.file.Files.setAttribute(store, "dos:readonly", true);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "read-only attribute unsupported here");
        }
        try {
            TestEnvironment.Reply reply = env.post("/api/v1/password",
                "{\"currentPassword\":\"" + TestEnvironment.PASSWORD + "\","
                    + "\"newPassword\":\"Another-Strong-Pass-42\"}",
                admin.cookie(), admin.csrf());
            assertEquals(500, reply.status());
            assertEquals("storage_unavailable", ApiAuthTest.errorCode(reply));
            // The in-memory password must be unchanged when persistence fails.
            assertEquals(200, env.post("/api/v1/session",
                "{\"username\":\"admin\",\"password\":\"" + TestEnvironment.PASSWORD + "\"}", null, null)
                .status());
        } finally {
            java.nio.file.Files.setAttribute(store, "dos:readonly", false);
        }
    }

    @Test
    void confirmationForAMissingSnapshotIsRejected() throws Exception {
        TestEnvironment.Reply reply = env.post("/api/v1/confirmations",
            "{\"action\":\"delete\",\"repositoryId\":\"local\",\"snapshotId\":\"ghost\"}",
            admin.cookie(), admin.csrf());
        assertEquals(404, reply.status());
    }

    @Test
    void taskListAndDetailExposeResults() throws Exception {
        env.post("/api/v1/backups", "{\"mode\":\"FULL\"}", admin.cookie(), admin.csrf());
        TestEnvironment.Reply list = env.get("/api/v1/tasks?limit=10", admin.cookie());
        assertEquals(200, list.status());
        List<?> items = (List<?>) list.json().get("items");
        assertTrue(items.size() >= 1);
        Map<?, ?> task = (Map<?, ?>) items.get(0);
        assertEquals("BACKUP", task.get("kind"));
        TestEnvironment.Reply detail = env.get("/api/v1/tasks/" + task.get("id"), admin.cookie());
        assertEquals(200, detail.status());
        assertEquals(task.get("id"), detail.json().get("id"));
        assertEquals(404, env.get("/api/v1/tasks/absent", admin.cookie()).status());
    }

    @Test
    void cancelReportsItsOutcome() throws Exception {
        assertEquals(202, env.post("/api/v1/tasks/fake:1/cancel", "{}", admin.cookie(), admin.csrf()).status());
        fake.cancelResult = io.github.zct_studio.barusikozako.api.BackupService.Cancellation.NOT_AVAILABLE;
        assertEquals(404, env.post("/api/v1/tasks/fake:2/cancel", "{}", admin.cookie(), admin.csrf()).status());
        fake.cancelResult = io.github.zct_studio.barusikozako.api.BackupService.Cancellation.TOO_LATE;
        assertEquals(409, env.post("/api/v1/tasks/fake:3/cancel", "{}", admin.cookie(), admin.csrf()).status());
    }

    @Test
    void viewerCanReadButCannotMutate() throws Exception {
        PasswordHasher hasher = new PasswordHasher("PBKDF2WithHmacSHA256");
        PasswordRecord record = hasher.hash("Viewer-Pass-12345".toCharArray(),
            new Config.Password("PBKDF2WithHmacSHA256", 16, 32, 600_000));
        env.users.addUser("observer", Role.VIEWER, record);
        TestEnvironment.Auth viewer = env.login("observer", "Viewer-Pass-12345");

        assertEquals(200, env.get("/api/v1/snapshots?limit=2", viewer.cookie()).status());
        TestEnvironment.Reply forbidden = env.post("/api/v1/backups", "{\"mode\":\"FULL\"}",
            viewer.cookie(), viewer.csrf());
        assertEquals(403, forbidden.status());
        assertEquals("forbidden", ApiAuthTest.errorCode(forbidden));
        assertEquals(403, env.delete("/api/v1/snapshots/local/snap-1", viewer.cookie(), viewer.csrf(), null).status());
    }

    @Test
    void statusAggregatesBackendInformation() throws Exception {
        TestEnvironment.Reply reply = env.get("/api/v1/status", admin.cookie());
        assertEquals(200, reply.status());
        Map<String, Object> body = reply.json();
        Map<?, ?> status = (Map<?, ?>) body.get("status");
        assertEquals("barusikozako_backendzstd", status.get("backend"));
        assertEquals(Boolean.TRUE, status.get("captureAvailable"));
        assertEquals("1.1.0", ((Map<?, ?>) body.get("version")).get("modVersion"));
        Map<?, ?> capabilities = (Map<?, ?>) body.get("capabilities");
        assertEquals("AVAILABLE", capabilities.get("BACKUP"));
        Map<?, ?> server = (Map<?, ?>) body.get("server");
        assertEquals("https", server.get("protocol"));
        assertNull(server.get("password"));
        assertEquals("PBKDF2WithHmacSHA256", ((Map<?, ?>) server.get("security")).get("algorithm"));
    }

    @Test
    void gameContextAuditAndConfigEndpointsWork() throws Exception {
        var game = new io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService.FakeGameContext();
        env.port.installGameContext(game);
        fake.emitAudit(new io.github.zct_studio.barusikozako.api.BackupEvent.Command(
            "/zako backup full", "Steve", java.util.Optional.empty()));

        Map<String, Object> status = env.get("/api/v1/status", admin.cookie()).json();
        Map<?, ?> gameView = (Map<?, ?>) status.get("game");
        assertEquals(Boolean.TRUE, gameView.get("available"));
        assertEquals(3, ((Number) gameView.get("onlinePlayerCount")).intValue());

        Map<String, Object> audit = env.get("/api/v1/audit", admin.cookie()).json();
        assertEquals(Boolean.TRUE, audit.get("supported"));
        org.junit.jupiter.api.Assertions.assertFalse(((List<?>) audit.get("items")).isEmpty());

        TestEnvironment.Reply msgReply = env.post("/api/v1/messages",
            "{\"target\":\"PLAYERS\",\"message\":\"Maintenance soon\"}", admin.cookie(), admin.csrf());
        assertEquals(200, msgReply.status());
        assertEquals("Maintenance soon", game.lastMessage);

        Map<String, Object> cfg = env.get("/api/v1/config", admin.cookie()).json();
        Map<?, ?> core = (Map<?, ?>) cfg.get("core");
        assertEquals(Boolean.TRUE, core.get("available"));
        assertEquals("3600", ((Map<?, ?>) core.get("entries")).get("scheduleIntervalSeconds"));

        TestEnvironment.Reply update = env.post("/api/v1/config",
            "{\"scope\":\"core\",\"key\":\"scheduleIntervalSeconds\",\"value\":\"1800\"}", admin.cookie(), admin.csrf());
        assertEquals(200, update.status());
        Map<?, ?> updatedCore = (Map<?, ?>) env.get("/api/v1/config", admin.cookie()).json().get("core");
        assertEquals("1800", ((Map<?, ?>) updatedCore.get("entries")).get("scheduleIntervalSeconds"));
    }

    @Test
    void auditBlacklistAndHourlyPersistenceWork(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir)
            throws Exception {
        var auditCfg = new io.github.zct_studio.barusikozako_web.config.Config.Audit(
            true, true, true, java.util.Set.of("zakobakadsl"), true);
        java.nio.file.Path logDir = tempDir.resolve("logs").resolve("barusikozako");
        try (var customPort = new io.github.zct_studio.barusikozako_web.bridge.BackupServicePort(5, auditCfg, logDir)) {
            customPort.install(fake);
            fake.emitAudit(new io.github.zct_studio.barusikozako.api.BackupEvent.ApiCall("zakobakadsl", "snapshots"));
            fake.emitAudit(new io.github.zct_studio.barusikozako.api.BackupEvent.ApiCall("other_mod", "status"));
            fake.emitAudit(new io.github.zct_studio.barusikozako.api.BackupEvent.Command(
                "/zako list", "Alex", java.util.Optional.empty()));

            var events = customPort.auditEvents();
            assertEquals(2, events.size());
            org.junit.jupiter.api.Assertions.assertTrue(
                events.stream().noneMatch(e -> "zakobakadsl".equals(e.integrationId())));

            java.util.List<java.nio.file.Path> files;
            try (var stream = java.nio.file.Files.list(logDir)) {
                files = stream.toList();
            }
            assertEquals(1, files.size());
            String name = files.get(0).getFileName().toString();
            org.junit.jupiter.api.Assertions.assertTrue(name.startsWith("audit-") && name.endsWith(".log"));
            String content = java.nio.file.Files.readString(files.get(0));
            org.junit.jupiter.api.Assertions.assertTrue(content.contains("other_mod"));
            org.junit.jupiter.api.Assertions.assertTrue(content.contains("/zako list"));
            org.junit.jupiter.api.Assertions.assertFalse(content.contains("zakobakadsl"));
        }
    }
}
