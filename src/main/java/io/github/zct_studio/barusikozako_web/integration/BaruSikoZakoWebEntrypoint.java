// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.integration;

import io.github.zct_studio.barusikozako.api.BackupIntegration;
import io.github.zct_studio.barusikozako.api.BackupService;
import io.github.zct_studio.barusikozako.api.GameContext;
import io.github.zct_studio.barusikozako_web.BaruSikoZako_Web;
import io.github.zct_studio.barusikozako_web.util.Log;

public final class BaruSikoZakoWebEntrypoint implements BackupIntegration {

    public BaruSikoZakoWebEntrypoint() {

    }

    @Override
    public void onBackupService(BackupService service) {
        // 先接上宿主日志再启动：Forge/NeoForge 客户端不把 System.Logger 写进 latest.log，
        // 否则启动失败时用户只能看到“控制台打不开”而拿不到任何原因。
        Log.setHostSink((level, message) -> {
            try {
                service.log(BackupService.LogLevel.valueOf(level), message);
            } catch (RuntimeException | LinkageError unsupported) {
                // 老宿主没有日志通道：保留 stderr 输出
            }
        });
        BaruSikoZako_Web.attach(port -> port.install(service));
    }

    @Override
    public void onGameContext(GameContext context) {
        BaruSikoZako_Web.attachGameContext(port -> port.installGameContext(context));
    }
}
