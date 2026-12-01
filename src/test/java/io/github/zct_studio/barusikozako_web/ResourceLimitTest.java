// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import io.github.zct_studio.barusikozako_web.web.TaskStream;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Resource exhaustion is simulated at the queue boundary instead of by allocating memory. */
class ResourceLimitTest {

    @Test
    void slowStreamClientIsDisconnectedInsteadOfGrowingMemory() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (TestEnvironment env = TestEnvironment.start(fake)) {
            TaskStream.Client client = env.stream.attach();
            // Never drain the client's queue: the 64 slot buffer must cap the damage.
            for (int i = 0; i < 500; i++) {
                env.stream.updated(new BackupPort.TaskInfo("task-" + i, "BACKUP", "local", "RUNNING",
                    i, 1000L, 10L, null, Instant.now(), Optional.empty()));
            }
            assertTrue(client.closed(), "an unresponsive client must be dropped");
            env.stream.detach(client);
        }
    }

    @Test
    void boundedQueueDropsRatherThanBlocksThePublisher() throws Exception {
        FakeBackupService fake = new FakeBackupService();
        try (TestEnvironment env = TestEnvironment.start(fake)) {
            TaskStream.Client client = env.stream.attach();
            long start = System.nanoTime();
            for (int i = 0; i < 2000; i++) {
                env.stream.baseline(List.of(new BackupPort.TaskInfo("t" + i, "BACKUP", "local", "QUEUED",
                    0, null, 0L, null, Instant.now(), Optional.empty())));
            }
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(elapsedMillis < 3_000, "publishing must never block on a slow client");
            assertFalse(client.closed() && env.stream.clientCount() > 1);
            env.stream.detach(client);
        }
    }
}
