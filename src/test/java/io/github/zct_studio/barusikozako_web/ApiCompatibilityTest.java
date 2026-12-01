// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako.api.BackupIntegration;
import io.github.zct_studio.barusikozako.api.BackupService;
import io.github.zct_studio.barusikozako_web.bridge.BackupServicePort;
import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.port.PortException;
import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the adapter against the real API bytecode. The entrypoint is instantiated the
 * way a loader would: reflectively, with a public no-argument constructor.
 */
class ApiCompatibilityTest {

    @Test
    void entrypointIsLoadableTheWayALoaderInstantiatesIt() throws Exception {
        Class<?> type = Class.forName("io.github.zct_studio.barusikozako_web.integration.BaruSikoZakoWebEntrypoint");
        assertTrue(BackupIntegration.class.isAssignableFrom(type));
        assertNotNull(type.getConstructor());
        assertTrue(Modifier.isPublic(type.getModifiers()));
    }

    @Test
    void queriesAreMappedFromThePublicApi() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (BackupServicePort port = new BackupServicePort(5)) {
            port.install(fake);
            assertTrue(port.available());
            assertEquals("local", port.repositories().toCompletableFuture().get(5, TimeUnit.SECONDS).get(0).id());
            BackupPort.SnapshotPage page = port.snapshots("local", 2, null).toCompletableFuture()
                .get(5, TimeUnit.SECONDS);
            assertEquals(2, page.items().size());
            assertNotNull(page.nextCursor());
            assertEquals("schedule", page.items().get(0).triggerSource());
            assertEquals("STRICT", page.items().get(0).consistency());

            BackupPort.Snapshot detail = port.snapshot("local", "snap-0").toCompletableFuture()
                .get(5, TimeUnit.SECONDS).orElseThrow();
            assertEquals("snap-0", detail.id());
            assertEquals("snap-0", detail.folderName());

            BackupPort.ServiceStatus status = port.status().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(status.captureAvailable());
            assertEquals("barusikozako_backendzstd", status.backend());

            assertTrue(port.capabilities().toCompletableFuture().get(5, TimeUnit.SECONDS)
                .get("BACKUP") == BackupPort.Availability.AVAILABLE);
            assertTrue(port.task("fake:1").toCompletableFuture().get(5, TimeUnit.SECONDS).isEmpty());
        }
    }

    @Test
    void commandsBecomeApiRequests() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (BackupServicePort port = new BackupServicePort(5)) {
            port.install(fake);
            BackupPort.SubmitOutcome outcome = port.submit(
                new BackupPort.Command.Backup("local", "world", "manual test", "FULL", null), "admin");
            assertTrue(outcome.accepted());
            Map<String, Object> summary = fake.lastRequestSummary();
            assertEquals("BACKUP", summary.get("kind"));
            assertEquals("FULL", summary.get("mode"));
            assertEquals("manual test", summary.get("reason"));
            assertEquals("web:admin", summary.get("operator"));

            port.submit(new BackupPort.Command.Verify("local", "snap-0", "QUICK"), "admin");
            assertEquals("QUICK", fake.lastRequestSummary().get("level"));

            port.submit(new BackupPort.Command.Restore("local", "snap-0", "world"), "admin");
            assertEquals("world", fake.lastRequestSummary().get("target"));

            port.submit(new BackupPort.Command.Delete("local", "snap-0"), "admin");
            assertEquals("DELETE", fake.lastRequestSummary().get("kind"));
        }
    }

    @Test
    void rejectionsAndRevocationAreNormalised() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (BackupServicePort port = new BackupServicePort(5)) {
            port.install(fake);
            fake.nextRejection = BackupService.Rejection.BUSY;
            BackupPort.SubmitOutcome busy = port.submit(
                new BackupPort.Command.Backup("local", "world", null, "FULL", null), "admin");
            assertFalse(busy.accepted());
            assertEquals("BUSY", busy.rejection());

            fake.revoked = true;
            PortException failure = assertThrows(PortException.class,
                () -> port.submit(new BackupPort.Command.Backup("local", "world", null, "FULL", null), "admin"));
            assertEquals("backend_unavailable", failure.code());
            assertFalse(port.available());
            assertTrue(port.status().toCompletableFuture().isCompletedExceptionally());
        }
    }

    @Test
    void transientUnavailabilityDoesNotDisableTheConsole() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (BackupServicePort port = new BackupServicePort(5)) {
            port.install(fake);
            fake.nextRejection = BackupService.Rejection.UNAVAILABLE;
            BackupPort.SubmitOutcome outcome = port.submit(
                new BackupPort.Command.Backup("local", "world", null, "FULL", null), "admin");
            assertFalse(outcome.accepted());
            assertEquals("UNAVAILABLE", outcome.rejection());
            // 一次“暂时不可用”只影响那一次提交，不能把整个控制台标记为撤销。
            assertTrue(port.available());
            assertEquals("local", port.repositories().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).get(0).id());
            assertTrue(port.status().toCompletableFuture().get(5, TimeUnit.SECONDS).captureAvailable());
        }
    }

    @Test
    void missingGrantIsForbiddenButDoesNotDisableTheConsole() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (BackupServicePort port = new BackupServicePort(5)) {
            port.install(fake);
            fake.unauthorized = new SecurityException("Repository is not authorized");
            java.util.concurrent.ExecutionException failure = assertThrows(
                java.util.concurrent.ExecutionException.class,
                () -> port.repositories().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof PortException portFailure
                && portFailure.code().equals("backend_forbidden"));
            // 权限不足只拒绝这一次操作，控制台仍然可用。
            assertTrue(port.available());
            fake.unauthorized = null;
            assertEquals("local", port.repositories().toCompletableFuture()
                .get(5, TimeUnit.SECONDS).get(0).id());
        }
    }

    @Test
    void invalidBaselineStyleCommandsAreRejectedBeforeReachingTheHost() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (BackupServicePort port = new BackupServicePort(5)) {
            port.install(fake);
            PortException failure = assertThrows(PortException.class, () -> port.submit(
                new BackupPort.Command.Backup("local", "world", null, "DIFFERENTIAL", null), "admin"));
            assertEquals("backend_rejected", failure.code());
            assertEquals(0, fake.submitCount);
        }
    }

    @Test
    void detachedPortReportsUnavailability() throws Exception {
        try (BackupServicePort port = new BackupServicePort(5)) {
            assertFalse(port.available());
            java.util.concurrent.ExecutionException failure = assertThrows(
                java.util.concurrent.ExecutionException.class,
                () -> port.status().toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof PortException portFailure
                && portFailure.code().equals("backend_unavailable"));
        }
    }
}
