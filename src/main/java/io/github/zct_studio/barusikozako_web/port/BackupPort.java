// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.port;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * The only surface the web layer knows. Implementations translate a host's backup
 * API into these values; nothing here refers to Minecraft or a mod loader.
 */
public interface BackupPort {

    /* ------------------------------------------------------------- read models */

    record Repository(String id, String displayName) {}

    record Snapshot(String repositoryId, String id, Instant createdAt, String sourceId, String consistency,
                    String triggerSource, String triggerReason, Map<String, String> triggerMetadata,
                    Long archiveBytes, Long logicalBytes, Long elapsedMillis, String layout,
                    String operatorName, String operatorId, String folderName) {}

    record SnapshotPage(List<Snapshot> items, String nextCursor) {}

    record TaskPage(List<TaskInfo> items, String nextCursor) {}

    record TaskResultView(String type, String snapshotId, String targetId, Long logicalBytes, Long archiveBytes,
                          Long elapsedMillis, Integer relaxedFiles, String level, Long entries, Long bytes,
                          String failure) {}

    record TaskInfo(String id, String kind, String repositoryId, String phase, long processedBytes, Long totalBytes,
                    Long elapsedMillis, String operator, Instant submittedAt, Optional<TaskResultView> result) {}

    record ServiceStatus(boolean captureAvailable, String backend, String repositoryId, String repositoryName,
                         String repositoryDirectory, long scheduleIntervalSeconds, String configurationDirectory) {}

    record Version(String modVersion, String apiVersion, Map<String, String> backends) {}

    /** 后端或拓展的加载器标识、显示名与版本；宿主未提供显示名时等于标识 */
    record ModInfo(String id, String name, String version) {}

    enum Availability { AVAILABLE, TEMPORARILY_UNAVAILABLE, UNSUPPORTED }

    record SubscriptionStatus(String state, String reason, boolean gap) {}

    /** 1.3.0 GameContext 只读服务器状态 */
    record GameStatus(boolean available, int onlinePlayerCount, boolean dedicatedServer, boolean worldLoaded) {
        public static GameStatus unavailable() {
            return new GameStatus(false, 0, false, false);
        }
    }

    /** 1.3.0 全局操作 / 命令 / API 调用审计事件 */
    record AuditEvent(String id, Instant timestamp, String type, String kind, String actor, String input,
                      String taskId, String resultType, String integrationId, String method) {}

    /* ---------------------------------------------------------------- commands */

    sealed interface Command {
        String repositoryId();

        record Backup(String repositoryId, String sourceId, String reason, String mode, String baselineSnapshotId)
            implements Command {}

        record Verify(String repositoryId, String snapshotId, String level) implements Command {}

        record Restore(String repositoryId, String snapshotId, String targetId) implements Command {}

        record Delete(String repositoryId, String snapshotId) implements Command {}
    }

    /** Accepted submissions carry the task id; rejections carry the host reason. */
    record SubmitOutcome(String taskId, String rejection) {
        public boolean accepted() { return taskId != null; }
    }

    /* ------------------------------------------------------------------ events */

    interface TaskSink {
        void baseline(List<TaskInfo> tasks);
        void updated(TaskInfo task);
        void evicted(String taskId);
        void closed(String reason, boolean gap);
    }

    interface HostEventSink {
        void audit(AuditEvent event);
        void game(GameStatus status);
    }

    CompletionStage<List<Repository>> repositories();

    CompletionStage<SnapshotPage> snapshots(String repositoryId, int limit, String cursor);

    CompletionStage<Optional<Snapshot>> snapshot(String repositoryId, String snapshotId);

    CompletionStage<TaskPage> tasks(int limit, String cursor);

    CompletionStage<Optional<TaskInfo>> task(String taskId);

    CompletionStage<ServiceStatus> status();

    CompletionStage<Version> version();

    default CompletionStage<List<ModInfo>> mods() {
        return java.util.concurrent.CompletableFuture.completedStage(List.of());
    }

    CompletionStage<Map<String, Availability>> capabilities();

    SubmitOutcome submit(Command command, String actor) throws PortException;

    String cancel(String taskId) throws PortException;

    void subscribe(TaskSink sink) throws PortException;

    void unsubscribe();

    SubscriptionStatus subscriptionStatus();

    boolean available();

    default GameStatus gameStatus() {
        return GameStatus.unavailable();
    }

    default boolean sendMessage(String target, String message) throws PortException {
        return false;
    }

    default boolean auditEventsSupported() {
        return false;
    }

    default List<AuditEvent> auditEvents() {
        return List.of();
    }

    default CompletionStage<Map<String, String>> configuration() {
        return java.util.concurrent.CompletableFuture.failedStage(PortException.unsupported("Configuration unavailable"));
    }

    default CompletionStage<Void> updateConfiguration(String key, String value) {
        return java.util.concurrent.CompletableFuture.failedStage(PortException.unsupported("Configuration unavailable"));
    }

    default CompletionStage<Map<String, String>> backendConfiguration(String backend) {
        return java.util.concurrent.CompletableFuture.failedStage(PortException.unsupported("Backend configuration unavailable"));
    }

    default CompletionStage<Void> updateBackendConfiguration(String backend, String key, String value) {
        return java.util.concurrent.CompletableFuture.failedStage(PortException.unsupported("Backend configuration unavailable"));
    }

    default void setHostEventSink(HostEventSink sink) {}
}
