// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.port.PortException;
import io.github.zct_studio.barusikozako_web.util.Json;
import io.github.zct_studio.barusikozako_web.util.Log;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public final class TaskStream implements BackupPort.TaskSink, BackupPort.HostEventSink, AutoCloseable {
    static final int CLIENT_QUEUE = 64;
    private static final String OVERFLOW = "\u0000overflow";
    private static final long[] BACKOFF_MILLIS = {1_000, 2_000, 5_000, 10_000, 30_000};

    public static final class Client {
        private final String id = Tokens.randomToken(8);
        private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(CLIENT_QUEUE);
        private volatile boolean closed;

        public String id() { return id; }

        public boolean closed() { return closed; }

        String next(long timeoutMillis) throws InterruptedException {
            return queue.poll(timeoutMillis, TimeUnit.MILLISECONDS);
        }

        static String overflowMarker() { return OVERFLOW; }

        boolean offer(String frame) {
            if (closed) return false;
            if (queue.offer(frame)) return true;
            terminate();
            return false;
        }

        void terminate() {
            closed = true;
            queue.clear();
            queue.offer(OVERFLOW);
        }

        void close() {
            closed = true;
            queue.clear();
        }
    }

    private final BackupPort port;
    private final Object lock = new Object();
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private boolean subscribed;
    private int failures;
    private long nextAttemptAt;

    public TaskStream(BackupPort port) {
        this.port = port;
        port.setHostEventSink(this);
    }

    public Client attach() throws PortException {
        Client client = new Client();
        clients.add(client);
        try {
            ensureSubscribed();
        } catch (PortException failure) {
            clients.remove(client);
            client.close();
            throw failure;
        }
        client.offer(frame("hello", Map.of("stream", "open", "serverTime", java.time.Instant.now().toString())));
        return client;
    }

    public void detach(Client client) {
        if (client == null) return;
        clients.remove(client);
        client.close();
        if (clients.isEmpty()) {
            synchronized (lock) {
                subscribed = false;
                failures = 0;
                nextAttemptAt = 0;
            }
            port.unsubscribe();
        }
    }

    public int clientCount() { return clients.size(); }

    public boolean subscribed() {
        synchronized (lock) { return subscribed; }
    }

    private void ensureSubscribed() throws PortException {
        synchronized (lock) {
            if (subscribed || clients.isEmpty()) return;
            if (System.currentTimeMillis() < nextAttemptAt) {
                throw PortException.busy("event stream is reconnecting");
            }
            port.subscribe(this);
            subscribed = true;
        }
    }

    /** Called by the maintenance timer; retries a dropped subscription and detects closure. */
    public void healthCheck() {
        if (clients.isEmpty()) {
            synchronized (lock) {
                if (subscribed) {
                    subscribed = false;
                    port.unsubscribe();
                }
                failures = 0;
                nextAttemptAt = 0;
            }
            return;
        }
        BackupPort.SubscriptionStatus status = port.subscriptionStatus();
        boolean closedSubscription;
        synchronized (lock) {
            closedSubscription = subscribed && status.state().equals("CLOSED");
        }
        if (closedSubscription) {
            handleClosed(status.reason() == null ? "CLOSED" : status.reason(), status.gap());
            return;
        }
        boolean retry;
        synchronized (lock) {
            retry = !subscribed && System.currentTimeMillis() >= nextAttemptAt;
        }
        if (retry) {
            try {
                ensureSubscribed();
            } catch (PortException failure) {
                broadcast(frame("stream", Map.of("stream", "unavailable", "code", failure.code())));
            }
        }
    }

    /* -------------------------------------------------------------------- sink */

    @Override
    public void baseline(List<BackupPort.TaskInfo> tasks) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tasks", tasks.stream().map(Views::task).toList());
        payload.put("stream", "ready");
        broadcast(frame("snapshot", payload));
    }

    @Override
    public void updated(BackupPort.TaskInfo task) {
        broadcast(frame("task", Views.task(task)));
    }

    @Override
    public void evicted(String taskId) {
        broadcast(frame("evicted", Map.of("id", taskId)));
    }

    @Override
    public void closed(String reason, boolean gap) {
        handleClosed(reason, gap);
    }

    @Override
    public void audit(BackupPort.AuditEvent event) {
        if (clients.isEmpty() || event == null) return;
        broadcast(frame("audit", Views.auditEvent(event)));
    }

    @Override
    public void game(BackupPort.GameStatus status) {
        if (clients.isEmpty() || status == null) return;
        broadcast(frame("game", Views.gameStatus(status)));
    }

    private void handleClosed(String reason, boolean gap) {
        synchronized (lock) {
            subscribed = false;
            failures = Math.min(failures + 1, BACKOFF_MILLIS.length);
            nextAttemptAt = System.currentTimeMillis() + BACKOFF_MILLIS[failures - 1];
        }
        boolean hostGone = reason.equals("HOST_STOPPED") || reason.equals("AUTHORIZATION_CHANGED");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stream", "closed");
        payload.put("reason", reason);
        payload.put("gap", gap);
        payload.put("retryInMillis", BACKOFF_MILLIS[failures - 1]);
        payload.put("hostGone", hostGone);
        broadcast(frame("stream", payload));
        Log.debug(() -> "Task stream closed: " + reason + " (gap=" + gap + ")");
    }

    private void broadcast(String frame) {
        clients.removeIf(client -> !client.offer(frame));
    }

    static String frame(String event, Object payload) {
        StringBuilder text = new StringBuilder(128);
        try {
            Json.write(payload, text);
        } catch (IOException e) {
            throw new IllegalStateException("cannot encode event", e);
        }
        return "event: " + event + "\ndata: " + text + "\n\n";
    }

    @Override
    public void close() {
        for (Client client : clients) client.close();
        clients.clear();
        synchronized (lock) {
            subscribed = false;
        }
        port.setHostEventSink(null);
        port.unsubscribe();
    }
}
