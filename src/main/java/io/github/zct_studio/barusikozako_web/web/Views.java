// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.security.SessionStore;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public final class Views {
    private Views() {}

    public static Map<String, Object> snapshot(BackupPort.Snapshot snapshot) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("repositoryId", snapshot.repositoryId());
        view.put("id", snapshot.id());
        view.put("createdAt", snapshot.createdAt() == null ? null : snapshot.createdAt().toString());
        view.put("sourceId", snapshot.sourceId());
        view.put("consistency", snapshot.consistency());
        view.put("layout", snapshot.layout());
        view.put("archiveBytes", snapshot.archiveBytes());
        view.put("logicalBytes", snapshot.logicalBytes());
        view.put("elapsedMillis", snapshot.elapsedMillis());
        view.put("operator", snapshot.operatorName());
        view.put("operatorId", snapshot.operatorId());
        view.put("folderName", snapshot.folderName());
        if (snapshot.triggerSource() != null || snapshot.triggerReason() != null) {
            Map<String, Object> trigger = new LinkedHashMap<>();
            trigger.put("source", snapshot.triggerSource());
            trigger.put("reason", snapshot.triggerReason());
            trigger.put("metadata", snapshot.triggerMetadata());
            view.put("trigger", trigger);
        }
        return view;
    }

    public static Map<String, Object> task(BackupPort.TaskInfo task) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", task.id());
        view.put("kind", task.kind());
        view.put("repositoryId", task.repositoryId());
        view.put("phase", task.phase());
        view.put("processedBytes", task.processedBytes());
        view.put("totalBytes", task.totalBytes());
        view.put("elapsedMillis", task.elapsedMillis());
        view.put("operator", task.operator());
        view.put("submittedAt", task.submittedAt() == null ? null : task.submittedAt().toString());
        view.put("result", task.result().map(Views::result).orElse(null));
        return view;
    }

    public static Map<String, Object> result(BackupPort.TaskResultView result) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("type", result.type());
        view.put("snapshotId", result.snapshotId());
        view.put("targetId", result.targetId());
        view.put("logicalBytes", result.logicalBytes());
        view.put("archiveBytes", result.archiveBytes());
        view.put("elapsedMillis", result.elapsedMillis());
        view.put("relaxedFiles", result.relaxedFiles());
        view.put("level", result.level());
        view.put("entries", result.entries());
        view.put("bytes", result.bytes());
        view.put("failure", result.failure());
        return view;
    }

    public static Map<String, Object> status(BackupPort.ServiceStatus status) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("captureAvailable", status.captureAvailable());
        view.put("backend", status.backend());
        view.put("repositoryId", status.repositoryId());
        view.put("repositoryName", status.repositoryName());
        view.put("repositoryDirectory", status.repositoryDirectory());
        view.put("scheduleIntervalSeconds", status.scheduleIntervalSeconds());
        view.put("configurationDirectory", status.configurationDirectory());
        return view;
    }

    public static Map<String, Object> version(BackupPort.Version version) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("modVersion", version.modVersion());
        view.put("apiVersion", version.apiVersion());
        view.put("backends", version.backends());
        return view;
    }

    public static Map<String, Object> session(SessionStore.Session session, String csrfToken, String username,
                                              String role, Instant expiresAt) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("authenticated", true);
        view.put("username", username);
        view.put("role", role);
        view.put("csrfToken", csrfToken);
        view.put("expiresAt", expiresAt == null ? null : expiresAt.toString());
        if (session != null) view.put("sessionId", session.id());
        return view;
    }

    public static Map<String, Object> error(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? code : message);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("error", error);
        return root;
    }

    public static Map<String, Object> gameStatus(BackupPort.GameStatus status) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("available", status.available());
        view.put("onlinePlayerCount", status.onlinePlayerCount());
        view.put("dedicatedServer", status.dedicatedServer());
        view.put("worldLoaded", status.worldLoaded());
        return view;
    }

    public static Map<String, Object> auditEvent(BackupPort.AuditEvent event) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", event.id());
        view.put("timestamp", event.timestamp() == null ? null : event.timestamp().toString());
        view.put("type", event.type());
        view.put("kind", event.kind());
        view.put("actor", event.actor());
        view.put("input", event.input());
        view.put("taskId", event.taskId());
        view.put("resultType", event.resultType());
        view.put("integrationId", event.integrationId());
        view.put("method", event.method());
        return view;
    }
}
