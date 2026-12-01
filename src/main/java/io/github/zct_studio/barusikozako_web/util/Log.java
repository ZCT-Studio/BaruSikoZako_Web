// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.util;

import java.text.MessageFormat;
import java.util.function.Supplier;

public final class Log {
    private static final System.Logger ROOT = System.getLogger("BaruSikoZako Web");

    /**
     * 宿主的日志通道。Forge/NeoForge 客户端不会把 System.Logger（JUL）写进 latest.log，
     * 集成在客户端启动失败时因此完全没有痕迹；主模组 1.2.0 起提供 log()，挂上后
     * 这些行会进入宿主日志（带容器 ID 前缀）。
     */
    @FunctionalInterface
    public interface HostSink {
        void log(String level, String message);
    }

    private static volatile HostSink hostSink;

    private Log() {}

    public static void setHostSink(HostSink sink) {
        hostSink = sink;
    }

    public static void info(String message, Object... args) {
        ROOT.log(System.Logger.Level.INFO, message, args);
        forward("INFO", message, args);
    }

    public static void warn(String message, Object... args) {
        ROOT.log(System.Logger.Level.WARNING, message, args);
        forward("WARN", message, args);
    }

    public static void error(String message, Throwable failure) {
        ROOT.log(System.Logger.Level.ERROR, message, failure);
        forward("ERROR", failure == null ? message : message + " (" + failure + ")");
    }

    public static void error(String message) {
        ROOT.log(System.Logger.Level.ERROR, message);
        forward("ERROR", message);
    }

    public static void debug(Supplier<String> message) {
        if (ROOT.isLoggable(System.Logger.Level.DEBUG)) ROOT.log(System.Logger.Level.DEBUG, message.get());
    }

    private static void forward(String level, String message, Object... args) {
        HostSink sink = hostSink;
        if (sink == null) return;
        String text = args == null || args.length == 0 ? message : format(message, args);
        try {
            sink.log(level, text);
        } catch (RuntimeException | LinkageError ignored) {
            // 宿主不支持日志通道时保持原有 stderr 输出即可
        }
    }

    private static String format(String message, Object[] args) {
        try {
            return MessageFormat.format(message, args);
        } catch (IllegalArgumentException malformed) {
            return message;
        }
    }
}
