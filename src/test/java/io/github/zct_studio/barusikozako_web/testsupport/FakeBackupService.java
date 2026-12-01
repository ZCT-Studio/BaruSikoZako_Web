// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.testsupport;

import io.github.zct_studio.barusikozako.api.BackupEvent;
import io.github.zct_studio.barusikozako.api.BackupRequest;
import io.github.zct_studio.barusikozako.api.BackupService;
import io.github.zct_studio.barusikozako.api.GameContext;
import io.github.zct_studio.barusikozako.api.ServerEventListener;
import io.github.zct_studio.barusikozako.api.SnapshotRef;
import io.github.zct_studio.barusikozako.api.TaskEvent;
import io.github.zct_studio.barusikozako.api.TaskId;
import io.github.zct_studio.barusikozako.api.TaskResult;
import io.github.zct_studio.barusikozako.api.TaskState;
import io.github.zct_studio.barusikozako.api.TaskSubscription;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-memory implementation of the real public API. Compiling this class proves that the
 * adapter targets the shipped interface, not a local imitation, and it lets tests drive
 * every rejection path without a Minecraft server.
 */
public class FakeBackupService implements BackupService {
    public static final String REPOSITORY = "local";
    public static final String SOURCE = "world";

    private final List<SnapshotInfo> snapshots = new CopyOnWriteArrayList<>();
    private final List<TaskInfo> tasks = new CopyOnWriteArrayList<>();
    private final List<Consumer<TaskEvent>> listeners = new CopyOnWriteArrayList<>();

    public volatile boolean revoked;
    public volatile boolean failQueries;
    /** 一次性的“权限不足”错误，用于验证它不会被当作授权撤销 */
    public volatile SecurityException unauthorized;
    public volatile Rejection nextRejection;
    public volatile boolean repositoryBusy;
    public volatile int submitCount;
    public volatile BackupRequest lastRequest;
    public volatile Optional<BackupOperator> lastOperator = Optional.empty();
    public volatile String subscriptionCloseReason = "HOST_STOPPED";
    public volatile boolean subscriptionClosed;
    public volatile Cancellation cancelResult = Cancellation.REQUESTED;

    private final List<FakeSubscription> subscriptions = new CopyOnWriteArrayList<>();
    private final List<Consumer<BackupEvent>> eventListeners = new CopyOnWriteArrayList<>();
    private final Map<String, String> coreConfig = new java.util.concurrent.ConcurrentHashMap<>(
        Map.of("scheduleIntervalSeconds", "3600", "retentionCount", "16"));
    private final Map<String, String> backendConfig = new java.util.concurrent.ConcurrentHashMap<>(
        Map.of("compressionLevel", "6", "threads", "4"));
    private int sequence;

    public FakeBackupService() {
        for (int i = 0; i < 6; i++) {
            snapshots.add(new SnapshotInfo(new SnapshotRef(REPOSITORY, "snap-" + i), Instant.now().minusSeconds(i * 3600L),
                SOURCE, BackupService.Consistency.STRICT,
                Optional.of(new BackupRequest.Trigger("schedule", "interval", Map.of("index", String.valueOf(i)))),
                OptionalLong.of(1024L * 1024 * (i + 1)), OptionalLong.of(2L * 1024 * 1024 * (i + 1)),
                Optional.of(Duration.ofSeconds(4 + i)), Optional.of(SnapshotLayout.FULL),
                Optional.of(new BackupOperator("Server", Optional.empty()))));
        }
    }

    private void check() {
        if (revoked) throw new SecurityException("Backup access has been revoked");
        if (unauthorized != null) throw unauthorized;
        if (failQueries) throw new IllegalStateException("repository offline");
    }

    /** 真实模组名样例：让界面可以验证「显示名 + 小字标识」的展示路径 */
    @Override
    public CompletionStage<List<ModInfo>> mods() {
        return CompletableFuture.completedStage(List.of(
            new ModInfo("barusikozako_backendzstd", "Zstd 备份后端", "1.1.0"),
            new ModInfo("barusikozako_web", "BaruSikoZako Web 备份控制台", "1.0.0")));
    }

    /* ------------------------------------------------------------------ queries */

    @Override
    public CompletionStage<Page<RepositoryInfo>> repositories(PageRequest page) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(new Page<>(List.of(new RepositoryInfo(REPOSITORY, "primary")),
            Optional.empty()));
    }

    @Override
    public CompletionStage<Page<SnapshotInfo>> snapshots(String repositoryId, PageRequest page) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        List<SnapshotInfo> filtered = new ArrayList<>(snapshots);
        int start = 0;
        if (page.continuation().isPresent()) {
            String after = page.continuation().orElseThrow();
            start = -1;
            for (int i = 0; i < filtered.size(); i++) {
                if (filtered.get(i).snapshot().snapshotId().equals(after)) {
                    start = i + 1;
                    break;
                }
            }
            if (start < 0) return CompletableFuture.completedFuture(new Page<>(List.of(), Optional.empty()));
        }
        int end = Math.min(filtered.size(), start + page.limit());
        Optional<String> next = end < filtered.size()
            ? Optional.of(filtered.get(end - 1).snapshot().snapshotId()) : Optional.empty();
        return CompletableFuture.completedFuture(new Page<>(filtered.subList(start, end), next));
    }

    @Override
    public CompletionStage<Optional<SnapshotInfo>> snapshot(SnapshotRef snapshot) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(snapshots.stream()
            .filter(info -> info.snapshot().equals(snapshot)).findFirst());
    }

    @Override
    public CompletionStage<Optional<Path>> snapshotDirectory(SnapshotRef snapshot) {
        return CompletableFuture.completedFuture(Optional.of(Path.of("config", "barusikozako", "repository",
            "snapshots", snapshot.snapshotId())));
    }

    @Override
    public CompletionStage<Page<TaskInfo>> tasks(PageRequest page) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        List<TaskInfo> all = new ArrayList<>(tasks);
        int start = 0;
        if (page.continuation().isPresent()) {
            String after = page.continuation().orElseThrow();
            start = -1;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).state().id().value().equals(after)) {
                    start = i + 1;
                    break;
                }
            }
            if (start < 0) return CompletableFuture.completedFuture(new Page<>(List.of(), Optional.empty()));
        }
        int end = Math.min(all.size(), start + page.limit());
        Optional<String> next = end < all.size()
            ? Optional.of(all.get(end - 1).state().id().value()) : Optional.empty();
        return CompletableFuture.completedFuture(new Page<>(all.subList(start, end), next));
    }

    @Override
    public CompletionStage<ServiceStatus> status() {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(new ServiceStatus(true, Optional.of("barusikozako_backendzstd"),
            Optional.of(new RepositoryInfo(REPOSITORY, "primary")),
            Optional.of(Path.of("config", "barusikozako", "repository")), 3600,
            Optional.of(Path.of("config", "barusikozako"))));
    }

    @Override
    public CompletionStage<VersionInfo> version() {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(new VersionInfo("1.1.0", Optional.of("1.1.0"),
            Map.of("barusikozako_backendzstd", "1.1.0")));
    }

    @Override
    public CompletionStage<List<CapabilityState>> capabilities() {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(List.of(
            new CapabilityState(BackupRequest.Kind.BACKUP, Availability.AVAILABLE),
            new CapabilityState(BackupRequest.Kind.VERIFY, Availability.AVAILABLE),
            new CapabilityState(BackupRequest.Kind.RESTORE, Availability.AVAILABLE),
            new CapabilityState(BackupRequest.Kind.DELETE, Availability.AVAILABLE)));
    }

    /* ----------------------------------------------------------------- commands */

    @Override
    public Submission submit(BackupRequest request) {
        return submit(request, Optional.empty());
    }

    @Override
    public Submission submit(BackupRequest request, Optional<BackupOperator> operator) {
        submitCount++;
        lastRequest = request;
        lastOperator = operator;
        if (revoked) throw new SecurityException("Backup access has been revoked");
        if (nextRejection != null) {
            Rejection rejection = nextRejection;
            nextRejection = null;
            return new Submission.Rejected(rejection);
        }
        if (repositoryBusy) return new Submission.Rejected(Rejection.BUSY);
        TaskId id = new TaskId("fake:" + (++sequence));
        CompletableFuture<TaskResult> completion = new CompletableFuture<>();
        TaskState queued = new TaskState(id, request.kind(), request.repositoryId(),
            TaskState.Phase.QUEUED, 0, OptionalLong.empty(), Optional.empty(), Duration.ZERO, operator);
        tasks.add(0, new TaskInfo(Instant.now(), queued));
        return new Submission.Accepted(id, completion);
    }

    @Override
    public Cancellation cancel(TaskId id) {
        return cancelResult;
    }

    @Override
    public Optional<TaskState> task(TaskId id) {
        return tasks.stream().map(TaskInfo::state)
            .filter(state -> state.id().equals(id)).findFirst();
    }

    @Override
    public CompletionStage<TaskSubscription> subscribe(Optional<String> repositoryId, Consumer<TaskEvent> listener) {
        if (revoked) throw new SecurityException("Backup access has been revoked");
        FakeSubscription subscription = new FakeSubscription(listener);
        subscriptions.add(subscription);
        listeners.add(listener);
        return CompletableFuture.completedFuture(subscription);
    }

    /* -------------------------------------------------------------------- test */

    public void emit(TaskEvent event) {
        for (Consumer<TaskEvent> listener : listeners) listener.accept(event);
    }

    public void progress(String taskId, long processed, Long total) {
        TaskState state = new TaskState(new TaskId(taskId), BackupRequest.Kind.BACKUP, REPOSITORY,
            TaskState.Phase.RUNNING, processed,
            total == null ? OptionalLong.empty() : OptionalLong.of(total), Optional.empty(), Duration.ofSeconds(2));
        emit(new TaskEvent.Progress(state));
    }

    public void closeSubscription(String reason) {
        subscriptionClosed = true;
        subscriptionCloseReason = reason;
        for (FakeSubscription subscription : subscriptions) subscription.closeWith(reason);
    }

    public int subscriptions() {
        return subscriptions.size();
    }

    public int activeSubscriptions() {
        return (int) subscriptions.stream().filter(FakeSubscription::isActive).count();
    }

    public void addSnapshot(String id) {
        snapshots.add(0, new SnapshotInfo(new SnapshotRef(REPOSITORY, id), Instant.now(), SOURCE,
            BackupService.Consistency.STRICT, Optional.empty()));
    }

    public Map<String, Object> lastRequestSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        BackupRequest request = lastRequest;
        if (request == null) return summary;
        summary.put("kind", request.kind().name());
        summary.put("repository", request.repositoryId());
        if (request instanceof BackupRequest.Backup backup) {
            summary.put("mode", backup.mode().name());
            summary.put("source", backup.sourceId());
            summary.put("reason", backup.trigger().reason());
            summary.put("baseline", backup.baseline().map(SnapshotRef::snapshotId).orElse(null));
        }
        if (request instanceof BackupRequest.Restore restore) summary.put("target", restore.targetId());
        if (request instanceof BackupRequest.Verify verify) summary.put("level", verify.level().name());
        lastOperator.ifPresent(operator -> summary.put("operator", operator.name()));
        return summary;
    }

    private final class FakeSubscription implements TaskSubscription {
        private final Consumer<TaskEvent> listener;
        private final List<TaskState> baseline;
        private State state = State.AWAITING_START;
        private Optional<CloseReason> reason = Optional.empty();
        private boolean gap;

        private FakeSubscription(Consumer<TaskEvent> listener) {
            this.listener = listener;
            this.baseline = tasks.stream().map(TaskInfo::state).toList();
        }

        @Override public List<TaskState> baseline() { return baseline; }

        @Override public Status start() {
            if (state == State.AWAITING_START) state = State.ACTIVE;
            return status();
        }

        @Override public Status status() { return new Status(state, reason, gap); }

        @Override public void close() { closeWith("CANCELLED"); }

        private void closeWith(String value) {
            state = State.CLOSED;
            reason = Optional.of(CloseReason.valueOf(value));
            gap = true;
            listeners.remove(listener);
        }

        private boolean isActive() { return state == State.ACTIVE; }
    }

    @Override
    public AutoCloseable subscribeEvents(Consumer<BackupEvent> listener) {
        eventListeners.add(listener);
        return () -> eventListeners.remove(listener);
    }

    public void emitAudit(BackupEvent event) {
        for (Consumer<BackupEvent> listener : eventListeners) listener.accept(event);
    }

    @Override
    public CompletionStage<Map<String, String>> configuration() {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(new LinkedHashMap<>(coreConfig));
    }

    @Override
    public CompletionStage<Void> updateConfiguration(String key, String value) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        coreConfig.put(key, value);
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletionStage<Map<String, String>> backendConfiguration(String backend) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        return CompletableFuture.completedFuture(new LinkedHashMap<>(backendConfig));
    }

    @Override
    public CompletionStage<Void> updateBackendConfiguration(String backend, String key, String value) {
        try {
            check();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        backendConfig.put(key, value);
        return CompletableFuture.completedFuture(null);
    }

    public static final class FakeGameContext implements GameContext {
        public volatile int players = 3;
        public volatile boolean worldLoaded = true;
        public volatile boolean dedicated = true;
        public volatile String lastMessage;
        private final List<ServerEventListener> serverListeners = new CopyOnWriteArrayList<>();

        @Override public int getOnlinePlayerCount() { return players; }
        @Override public boolean isDedicatedServer() { return dedicated; }
        @Override public boolean isWorldLoaded() { return worldLoaded; }
        @Override public void sendMessageToAdmins(String message) { lastMessage = message; }
        @Override public void sendMessageToPlayers(String message) { lastMessage = message; }
        @Override public AutoCloseable subscribeServerEvents(ServerEventListener listener) {
            serverListeners.add(listener);
            return () -> serverListeners.remove(listener);
        }
    }
}
