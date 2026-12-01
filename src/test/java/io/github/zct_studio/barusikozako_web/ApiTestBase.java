// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.http.HttpRuntime;
import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** Each test gets its own listener, session table, rate limiter and fake backend. */
abstract class ApiTestBase {
    protected FakeBackupService fake;
    protected TestEnvironment env;
    protected TestEnvironment.Auth admin;

    @BeforeEach
    void startEnvironment() throws Exception {
        fake = new FakeBackupService();
        env = startWithRetry(fake);
        admin = env.login(TestEnvironment.ADMIN, TestEnvironment.PASSWORD);
    }

    /** 端口由操作系统临时分配，极小概率被其它进程抢占；这里重试几次而不是让测试变脆。 */
    static TestEnvironment startWithRetry(FakeBackupService fake) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                return TestEnvironment.start(fake);
            } catch (HttpRuntime.StartupException busy) {
                last = busy;
                if (!busy.getMessage().contains("already in use")) throw busy;
            }
        }
        throw last;
    }

    @AfterEach
    void stopEnvironment() {
        if (env != null) env.close();
    }
}
