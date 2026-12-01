// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.bench;

import io.github.zct_studio.barusikozako.api.BackupEvent;
import io.github.zct_studio.barusikozako.api.TaskId;
import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;

/**
 * Manual development harness: starts the real stack against a fake backend and keeps it
 * running so the interface can be inspected in a browser. Not used by the test suite.
 *
 * <pre>java -cp ... io.github.zct_studio.barusikozako_web.bench.DevServer 600000</pre>
 */
public final class DevServer {
    private DevServer() {}

    public static void main(String[] args) throws Exception {
        long millis = args.length > 0 ? Long.parseLong(args[0]) : 600_000;
        // "uninitialized" keeps the user store empty and uses the loopback enrollment mode,
        // so the first-run screen can be inspected without a token.
        boolean uninitialized = args.length > 1 && args[1].equals("uninitialized");
        FakeBackupService fake = new FakeBackupService();
        TestEnvironment env = uninitialized
            ? TestEnvironment.startUninitialized(fake, java.util.Map.of("enrollment", "loopback"))
            : TestEnvironment.start(fake);
        if (!uninitialized) {
            env.port.installGameContext(new FakeBackupService.FakeGameContext());
            fake.emitAudit(new BackupEvent.Command("/zako backup full", "Steve", java.util.Optional.empty()));
            fake.emitAudit(new BackupEvent.Operation(BackupEvent.Kind.BACKUP, "web:admin",
                java.util.Optional.of(new TaskId("fake:1")), java.util.Optional.empty()));
            fake.emitAudit(new BackupEvent.ApiCall("barusikozako_web", "snapshots"));
            TestEnvironment.Auth auth = env.login(TestEnvironment.ADMIN, TestEnvironment.PASSWORD);
            // Seed one running task so the live progress surface can be inspected.
            env.post("/api/v1/backups", "{\"mode\":\"FULL\",\"note\":\"dev harness\"}",
                auth.cookie(), auth.csrf());
            new Thread(() -> {
                long processed = 0;
                while (true) {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException e) {
                        return;
                    }
                    processed = Math.min(processed + 180_000_000L, 2_400_000_000L);
                    fake.progress("fake:1", processed, 2_400_000_000L);
                }
            }, "dev-progress").start();
        }
        System.out.println("URL=" + env.base);
        System.out.println("USER=" + TestEnvironment.ADMIN);
        System.out.println("PASS=" + TestEnvironment.PASSWORD);
        System.out.println("PORT=" + env.portNumber);
        System.out.println("READY");
        Thread.sleep(millis);
        env.close();
    }
}
