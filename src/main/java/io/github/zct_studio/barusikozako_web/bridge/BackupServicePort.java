// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.bridge;

import io.github.zct_studio.barusikozako.api.BackupEvent;
import io.github.zct_studio.barusikozako.api.BackupService;
import io.github.zct_studio.barusikozako.api.GameContext;
import io.github.zct_studio.barusikozako.api.ServerEventListener;
import io.github.zct_studio.barusikozako.api.TaskEvent;
import io.github.zct_studio.barusikozako.api.TaskId;
import io.github.zct_studio.barusikozako.api.TaskSubscription;
import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.port.PortException;
import io.github.zct_studio.barusikozako_web.util.Json;
import io.github.zct_studio.barusikozako_web.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class BackupServicePort implements BackupPort, AutoCloseable {
    private static final int MAX_PAGE = 256;
    private static final int MAX_AUDIT_HISTORY = 120;
    private static final DateTimeFormatter AUDIT_HOUR_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH");

    private final int timeoutSeconds;
    private final Config.Audit auditConfig;
    private final Path auditLogDirectory;
    private final Object auditFileLock = new Object();
    private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "BaruSikoZako Web port timeout");
        thread.setDaemon(true);
        return thread;
    });
    private final Object lock = new Object();
    private final Deque<AuditEvent> auditHistory = new ArrayDeque<>(MAX_AUDIT_HISTORY);
    private final AtomicLong auditSequence = new AtomicLong();

    private volatile BackupService service;
    private volatile GameContext gameContext;
    private volatile boolean revoked;
    private volatile boolean auditSupported;
    private volatile TaskSink sink;
    private volatile HostEventSink hostSink;
    private TaskSubscription subscription;
    private AutoCloseable auditSubscription;
    private AutoCloseable serverEventSubscription;

    public BackupServicePort(int timeoutSeconds) {
        this(timeoutSeconds, new Config.Audit(true, true, false, java.util.Set.of("zakobakadsl"), false),
            Path.of("logs", "barusikozako"));
    }

    public BackupServicePort(int timeoutSeconds, Config.Audit auditConfig) {
        this(timeoutSeconds, auditConfig, Path.of("logs", "barusikozako"));
    }

    public BackupServicePort(int timeoutSeconds, Config.Audit auditConfig, Path auditLogDirectory) {
        this.timeoutSeconds = Math.max(1, timeoutSeconds);
        this.auditConfig = auditConfig == null
            ? new Config.Audit(true, true, false, java.util.Set.of("zakobakadsl"), false)
            : auditConfig;
        this.auditLogDirectory = auditLogDirectory == null
            ? Path.of("logs", "barusikozako")
            : auditLogDirectory;
    }

    public void install(BackupService service) {
        if (service == null) throw new IllegalArgumentException("missing backup service");
        synchronized (lock) {
            closeSubscription();
            closeAuditSubscription();
            this.service = service;
            this.revoked = false;
            this.auditSupported = false;
            if (auditConfig.command() || auditConfig.operation() || auditConfig.apiCall()) {
                try {
                    this.auditSubscription = service.subscribeEvents(this::onBackupEvent);
                    this.auditSupported = true;
                } catch (RuntimeException | LinkageError unsupported) {
                    Log.debug(() -> "Global backup event observation unavailable: "
                        + unsupported.getClass().getSimpleName());
                }
            }
        }
        Log.info("Backup API attached");
    }

    public void installGameContext(GameContext context) {
        if (context == null) return;
        synchronized (lock) {
            closeServerEventSubscription();
            this.gameContext = context;
            try {
                this.serverEventSubscription = context.subscribeServerEvents(new ServerEventListener() {
                    @Override public void onServerStarted() { emitGameStatus(); }
                    @Override public void onServerEmpty() { emitGameStatus(); }
                    @Override public void onServerOccupied() { emitGameStatus(); }
                });
            } catch (RuntimeException | LinkageError unsupported) {
                Log.debug(() -> "Server event subscription unavailable: " + unsupported.getClass().getSimpleName());
            }
        }
        emitGameStatus();
    }

    @Override public boolean available() {
        return service != null && !revoked;
    }

    private BackupService require() throws PortException {
        BackupService current = service;
        if (current == null) throw PortException.unavailable("backup integration is not attached");
        if (revoked) throw PortException.unavailable("backup integration was revoked by the host");
        return current;
    }

    @Override
    public CompletionStage<List<Repository>> repositories() {
        return guarded(() -> require().repositories(new BackupService.PageRequest(MAX_PAGE, Optional.empty())))
            .thenApply(page -> page.items().stream().map(ApiMapping::repository).toList());
    }

    @Override
    public CompletionStage<SnapshotPage> snapshots(String repositoryId, int limit, String cursor) {
        int size = Math.min(MAX_PAGE, Math.max(1, limit));
        Optional<String> continuation = cursor == null || cursor.isBlank() ? Optional.empty() : Optional.of(cursor);
        return guarded(() -> require().snapshots(repositoryId, new BackupService.PageRequest(size, continuation)))
            .thenApply(page -> new SnapshotPage(
                page.items().stream().map(info -> ApiMapping.snapshot(info, null)).toList(),
                page.next().orElse(null)));
    }

    @Override
    public CompletionStage<Optional<Snapshot>> snapshot(String repositoryId, String snapshotId) {
        var ref = ApiMapping.snapshotRef(repositoryId, snapshotId);
        return guarded(() -> require().snapshot(ref)).thenCompose(found -> {
            if (found.isEmpty()) return CompletableFuture.completedFuture(Optional.<Snapshot>empty());
            return guarded(() -> require().snapshotFolderName(ref))
                .handle((name, failure) -> found.map(info -> ApiMapping.snapshot(info, name.orElse(null))))
                .thenApply(value -> value);
        });
    }

    @Override
    public CompletionStage<TaskPage> tasks(int limit, String cursor) {
        int size = Math.min(MAX_PAGE, Math.max(1, limit));
        Optional<String> continuation = cursor == null || cursor.isBlank() ? Optional.empty() : Optional.of(cursor);
        return guarded(() -> require().tasks(new BackupService.PageRequest(size, continuation)))
            .thenApply(page -> new TaskPage(
                page.items().stream().map(info -> ApiMapping.task(info.state(), info.submittedAt())).toList(),
                page.next().orElse(null)));
    }

    @Override
    public CompletionStage<Optional<TaskInfo>> task(String taskId) {
        try {
            return CompletableFuture.completedFuture(require().task(new TaskId(taskId)).map(ApiMapping::task));
        } catch (PortException e) {
            return CompletableFuture.failedFuture(e);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(failure(e));
        }
    }

    @Override
    public CompletionStage<ServiceStatus> status() {
        return guarded(() -> require().status()).thenApply(status -> new ServiceStatus(
            status.captureAvailable(),
            status.backend().orElse(null),
            status.repository().map(BackupService.RepositoryInfo::id).orElse(null),
            status.repository().map(BackupService.RepositoryInfo::displayName).orElse(null),
            status.repositoryDirectory().map(Path::toString).orElse(null),
            status.scheduleIntervalSeconds(),
            status.configurationDirectory().map(Path::toString).orElse(null)));
    }

    @Override
    public CompletionStage<Version> version() {
        return guarded(() -> require().version()).thenApply(info ->
            new Version(info.modVersion(), info.apiVersion().orElse(null), info.backends()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public CompletionStage<List<ModInfo>> mods() {
        java.lang.reflect.Method accessor = MODS;
        if (accessor == null) return CompletableFuture.completedStage(List.of());
        try {
            CompletionStage<List<?>> stage = (CompletionStage<List<?>>) accessor.invoke(require());
            return timeout(stage).thenApply(items -> items.stream().map(BackupServicePort::modInfo).toList());
        } catch (PortException e) {
            return CompletableFuture.failedFuture(e);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return CompletableFuture.completedStage(List.of());
        }
    }

    private static final java.lang.reflect.Method MODS = modsAccessor();

    private static java.lang.reflect.Method modsAccessor() {
        try {
            return BackupService.class.getMethod("mods");
        } catch (NoSuchMethodException absent) {
            return null;
        }
    }

    private static ModInfo modInfo(Object value) {
        try {
            Class<?> type = value.getClass();
            return new ModInfo(String.valueOf(type.getMethod("id").invoke(value)),
                String.valueOf(type.getMethod("name").invoke(value)),
                String.valueOf(type.getMethod("version").invoke(value)));
        } catch (ReflectiveOperationException | RuntimeException unusable) {
            String text = String.valueOf(value);
            return new ModInfo(text, text, "unknown");
        }
    }

    @Override
    public CompletionStage<Map<String, Availability>> capabilities() {
        return guarded(() -> require().capabilities()).thenApply(states -> {
            Map<String, Availability> result = new LinkedHashMap<>();
            states.forEach(state -> result.put(state.operation().name(),
                BackupPort.Availability.valueOf(state.availability().name())));
            return Map.copyOf(result);
        });
    }

    private <T> CompletionStage<T> guarded(Call<T> call) {
        try {
            return timeout(call.invoke());
        } catch (PortException e) {
            return CompletableFuture.failedFuture(e);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(failure(e));
        }
    }

    @FunctionalInterface
    private interface Call<T> {
        CompletionStage<T> invoke() throws PortException;
    }

    private <T> CompletionStage<T> timeout(CompletionStage<T> stage) {
        CompletableFuture<T> out = new CompletableFuture<>();
        stage.whenComplete((value, error) -> {
            if (error == null) out.complete(value);
            else out.completeExceptionally(failure(error));
        });
        var timer = timers.schedule(() -> out.completeExceptionally(
            PortException.timeout("host query exceeded " + timeoutSeconds + "s")),
            timeoutSeconds, TimeUnit.SECONDS);
        out.whenComplete((value, error) -> timer.cancel(false));
        return out;
    }

    @Override
    public SubmitOutcome submit(Command command, String actor) throws PortException {
        BackupService current = require();
        io.github.zct_studio.barusikozako.api.BackupRequest request;
        try {
            request = ApiMapping.request(command);
        } catch (IllegalArgumentException e) {
            throw PortException.invalid(e.getMessage());
        }
        Optional<BackupService.BackupOperator> operator = actor == null || actor.isBlank()
            ? Optional.empty()
            : Optional.of(new BackupService.BackupOperator("web:" + actor, Optional.empty()));
        BackupService.Submission submission;
        try {
            submission = current.submit(request, operator);
        } catch (RuntimeException e) {
            throw failure(e);
        }
        if (submission instanceof BackupService.Submission.Accepted accepted) {
            return new SubmitOutcome(accepted.id().value(), null);
        }
        if (submission instanceof BackupService.Submission.Rejected rejected) {
            // UNAVAILABLE 只表示当前这一刻无法受理（宿主未就绪、捕获被占用或配置暂不可用），
            // 不是撤销授权；把整个端口标记为撤销会让控制台在此后永久失效，直到下一次绑定。
            return new SubmitOutcome(null, rejected.reason().name());
        }
        throw PortException.internal("unknown submission result", null);
    }

    @Override
    public String cancel(String taskId) throws PortException {
        BackupService current = require();
        try {
            return current.cancel(new TaskId(taskId)).name();
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    @Override
    public void subscribe(TaskSink sink) throws PortException {
        BackupService current = require();
        synchronized (lock) {
            closeSubscription();
            this.sink = sink;
            CompletionStage<TaskSubscription> stage;
            try {
                stage = current.subscribe(Optional.empty(), this::onEvent);
            } catch (RuntimeException e) {
                this.sink = null;
                throw failure(e);
            }
            timeout(stage).whenComplete((created, error) -> {
                if (error != null) {
                    PortException failure = error instanceof PortException portFailure
                        ? portFailure
                        : failure(error);
                    notifyClosed(sink, failure.code(), true);
                    return;
                }
                synchronized (lock) {
                    if (this.sink != sink) {
                        created.close();
                        return;
                    }
                    subscription = created;
                }
                try {
                    sink.baseline(created.baseline().stream().map(ApiMapping::task).toList());
                    TaskSubscription.Status status = created.start();
                    if (status.state() == TaskSubscription.State.CLOSED) {
                        notifyClosed(sink, status.reason().map(Enum::name).orElse("CLOSED"), status.eventGap());
                    }
                } catch (RuntimeException e) {
                    Log.warn("Task baseline delivery failed: {0}", e.getClass().getName());
                    created.close();
                    notifyClosed(sink, "LISTENER_FAILED", true);
                }
            });
        }
    }

    private void onEvent(TaskEvent event) {
        TaskSink target = sink;
        if (target == null) return;
        try {
            if (event instanceof TaskEvent.StateChanged changed) {
                target.updated(ApiMapping.task(changed.state()));
            } else if (event instanceof TaskEvent.Progress progress) {
                target.updated(ApiMapping.task(progress.state()));
            } else if (event instanceof TaskEvent.Evicted evicted) {
                target.evicted(evicted.id().value());
            }
        } catch (RuntimeException e) {
            Log.warn("Task event delivery failed: {0}", e.getClass().getName());
        }
    }

    private void notifyClosed(TaskSink target, String reason, boolean gap) {
        try {
            target.closed(reason, gap);
        } catch (RuntimeException e) {
            Log.warn("Task close notification failed: {0}", e.getClass().getName());
        }
    }

    @Override
    public void unsubscribe() {
        synchronized (lock) {
            closeSubscription();
            sink = null;
        }
    }

    private void closeSubscription() {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (RuntimeException e) {
                Log.warn("Unable to close task subscription: {0}", e.getClass().getName());
            }
            subscription = null;
        }
    }

    @Override
    public SubscriptionStatus subscriptionStatus() {
        TaskSubscription current;
        synchronized (lock) {
            current = subscription;
        }
        if (current == null) {
            return new SubscriptionStatus(sink == null ? "NONE" : "PENDING", null, false);
        }
        TaskSubscription.Status status = current.status();
        return new SubscriptionStatus(status.state().name(), status.reason().map(Enum::name).orElse(null),
            status.eventGap());
    }

    private static boolean isHostStopped(IllegalStateException failure) {
        String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);
        return message.contains("has stopped") || message.contains("has been closed") || message.contains("was closed");
    }

    private PortException failure(Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
            && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof PortException portFailure) return portFailure;
        if (cause instanceof TimeoutException) return PortException.timeout("host query timed out");
        if (cause instanceof SecurityException security) {
            String message = security.getMessage() == null ? "" : security.getMessage().toLowerCase(Locale.ROOT);
            // 只有宿主明确撤销绑定才值得把端口整体下线。缺某项授权（"not authorized"）只是
            // 这一次操作被拒，若据此撤销会让删除/恢复被拒一次后整个控制台永久不可用。
            if (message.contains("revoked")) {
                revoked = true;
                return PortException.unavailable("backup access was revoked: " + security.getMessage());
            }
            return PortException.forbidden(security.getMessage());
        }
        if (cause instanceof IllegalStateException stopped && isHostStopped(stopped)) {
            // 宿主已停止/关闭（例如世界正在重启）属于暂时不可用，重新绑定后即可恢复。
            return PortException.unavailable("backup host is not running: " + stopped.getMessage());
        }
        if (cause instanceof RejectedExecutionException) {
            return PortException.busy("host query queue is saturated");
        }
        if (cause instanceof UnsupportedOperationException unsupported) {
            return PortException.unsupported(unsupported.getMessage());
        }
        if (cause instanceof IllegalArgumentException invalid) {
            return PortException.invalid(invalid.getMessage());
        }
        if (cause instanceof IOException) {
            return PortException.internal("repository query failed", cause);
        }
        return PortException.internal(cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
    }

    @Override
    public void close() {
        unsubscribe();
        synchronized (lock) {
            closeAuditSubscription();
            closeServerEventSubscription();
            hostSink = null;
        }
        timers.shutdownNow();
    }

    private void closeAuditSubscription() {
        if (auditSubscription != null) {
            try {
                auditSubscription.close();
            } catch (Exception e) {
                Log.warn("Unable to close audit event subscription: {0}", e.getClass().getName());
            }
            auditSubscription = null;
        }
    }

    private void closeServerEventSubscription() {
        if (serverEventSubscription != null) {
            try {
                serverEventSubscription.close();
            } catch (Exception e) {
                Log.warn("Unable to close server event subscription: {0}", e.getClass().getName());
            }
            serverEventSubscription = null;
        }
    }

    @Override
    public void setHostEventSink(HostEventSink sink) {
        this.hostSink = sink;
    }

    private void emitGameStatus() {
        HostEventSink target = hostSink;
        if (target != null) {
            try {
                target.game(gameStatus());
            } catch (RuntimeException e) {
                Log.warn("Game status delivery failed: {0}", e.getClass().getName());
            }
        }
    }

    private void onBackupEvent(BackupEvent event) {
        if (event == null) return;
        String id = "audit-" + auditSequence.incrementAndGet();
        Instant now = Instant.now();
        AuditEvent mapped;
        if (event instanceof BackupEvent.Command command) {
            if (!auditConfig.command()) return;
            mapped = new AuditEvent(id, now, "COMMAND", "COMMAND", command.executor(), command.input(),
                null, null, null, null);
        } else if (event instanceof BackupEvent.Operation op) {
            if (!auditConfig.operation()) return;
            mapped = new AuditEvent(id, now, "OPERATION", op.kind().name(), op.actor(), null,
                op.taskId().map(TaskId::value).orElse(null),
                op.result().map(r -> ApiMapping.result(r).type()).orElse(null),
                null, null);
        } else if (event instanceof BackupEvent.ApiCall call) {
            if (!auditConfig.apiCall()) return;
            if (call.integrationId() != null
                && auditConfig.apiBlacklist().contains(call.integrationId().toLowerCase(Locale.ROOT))) {
                return;
            }
            mapped = new AuditEvent(id, now, "API_CALL", "API_CALL", null, null,
                null, null, call.integrationId(), call.method());
        } else {
            return;
        }
        synchronized (auditHistory) {
            if (auditHistory.size() >= MAX_AUDIT_HISTORY) auditHistory.removeLast();
            auditHistory.addFirst(mapped);
        }
        if (auditConfig.persist()) {
            persistAuditEvent(mapped);
        }
        HostEventSink target = hostSink;
        if (target != null) {
            try {
                target.audit(mapped);
            } catch (RuntimeException e) {
                Log.warn("Audit event delivery failed: {0}", e.getClass().getName());
            }
        }
    }

    private void persistAuditEvent(AuditEvent event) {
        String hour = AUDIT_HOUR_FORMAT.format(LocalDateTime.ofInstant(event.timestamp(), ZoneId.systemDefault()));
        Path file = auditLogDirectory.resolve("audit-" + hour + ".log");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("timestamp", event.timestamp().toString());
        row.put("type", event.type());
        row.put("kind", event.kind());
        if (event.actor() != null) row.put("actor", event.actor());
        if (event.input() != null) row.put("input", event.input());
        if (event.taskId() != null) row.put("taskId", event.taskId());
        if (event.resultType() != null) row.put("resultType", event.resultType());
        if (event.integrationId() != null) row.put("integrationId", event.integrationId());
        if (event.method() != null) row.put("method", event.method());
        StringBuilder line = new StringBuilder(160);
        try {
            Json.write(row, line);
            line.append('\n');
            synchronized (auditFileLock) {
                Files.createDirectories(auditLogDirectory);
                Files.writeString(file, line.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException e) {
            Log.warn("Unable to persist audit log to {0}: {1}", file, e.getMessage());
        }
    }

    @Override
    public GameStatus gameStatus() {
        GameContext ctx = gameContext;
        if (ctx == null) return GameStatus.unavailable();
        try {
            boolean loaded = ctx.isWorldLoaded();
            if (!loaded) return new GameStatus(false, 0, ctx.isDedicatedServer(), false);
            return new GameStatus(true, ctx.getOnlinePlayerCount(), ctx.isDedicatedServer(), true);
        } catch (IllegalStateException | LinkageError unavailable) {
            return GameStatus.unavailable();
        }
    }

    @Override
    public boolean sendMessage(String target, String message) throws PortException {
        if (message == null || message.isBlank()) throw PortException.invalid("message is required");
        String normalized = target == null ? "PLAYERS" : target.trim().toUpperCase(Locale.ROOT);
        GameContext ctx = gameContext;
        if (ctx != null) {
            try {
                if ("ADMINS".equals(normalized)) {
                    ctx.sendMessageToAdmins(message);
                    return true;
                }
                if ("PLAYERS".equals(normalized) || "ALL".equals(normalized)) {
                    ctx.sendMessageToPlayers(message);
                    return true;
                }
            } catch (IllegalStateException unavailable) {
                // Fall back to BackupService.sendMessage when GameContext is unavailable.
            }
        }
        BackupService current = require();
        BackupService.MessageTarget msgTarget = "ADMINS".equals(normalized)
            ? BackupService.MessageTarget.ADMINS
            : "EXECUTOR".equals(normalized)
                ? BackupService.MessageTarget.EXECUTOR
                : BackupService.MessageTarget.ALL;
        try {
            current.sendMessage(msgTarget, message);
            return true;
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    @Override
    public boolean auditEventsSupported() {
        return auditSupported;
    }

    @Override
    public List<AuditEvent> auditEvents() {
        synchronized (auditHistory) {
            return new ArrayList<>(auditHistory);
        }
    }

    @Override
    public CompletionStage<Map<String, String>> configuration() {
        return guarded(() -> require().configuration());
    }

    @Override
    public CompletionStage<Void> updateConfiguration(String key, String value) {
        return guarded(() -> require().updateConfiguration(key, value));
    }

    @Override
    public CompletionStage<Map<String, String>> backendConfiguration(String backend) {
        return guarded(() -> require().backendConfiguration(backend));
    }

    @Override
    public CompletionStage<Void> updateBackendConfiguration(String backend, String key, String value) {
        return guarded(() -> require().updateBackendConfiguration(backend, key, value));
    }
}
