// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.http.ApiError;
import io.github.zct_studio.barusikozako_web.http.Request;
import io.github.zct_studio.barusikozako_web.http.Router;
import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.port.PortException;
import io.github.zct_studio.barusikozako_web.security.SessionStore;
import io.github.zct_studio.barusikozako_web.util.Json;
import io.github.zct_studio.barusikozako_web.util.Json.ParseException;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.io.IOException;
import java.io.Writer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

public final class ApiHandlers {
    private static final int MAX_PAGE = 256;
    private static final int DEFAULT_PAGE = 64;

    private final Config config;
    private final BackupPort port;
    private final BackupFacade facade;
    private final AuthService auth;
    private final SessionStore sessions;
    private final TaskStream stream;
    private final Confirmations confirmations;
    private final Idempotency idempotency;
    private final Supplier<Map<String, Object>> serverInfo;
    private final String uiVersion;
    private final Router router = new Router();

    public ApiHandlers(Config config, BackupPort port, BackupFacade facade, AuthService auth, SessionStore sessions,
                       TaskStream stream, Confirmations confirmations, Idempotency idempotency,
                       Supplier<Map<String, Object>> serverInfo, String uiVersion) {
        this.config = config;
        this.port = port;
        this.facade = facade;
        this.auth = auth;
        this.sessions = sessions;
        this.stream = stream;
        this.confirmations = confirmations;
        this.idempotency = idempotency;
        this.serverInfo = serverInfo;
        this.uiVersion = uiVersion;
        register();
    }

    public Router router() { return router; }

    private void register() {
        router.add("POST", "/api/v1/session", Router.Access.PUBLIC, this::login);
        router.add("GET", "/api/v1/session", Router.Access.PUBLIC, this::currentSession);
        router.add("DELETE", "/api/v1/session", Router.Access.USER, this::logout);
        router.add("POST", "/api/v1/bootstrap", Router.Access.PUBLIC, this::bootstrap);
        router.add("POST", "/api/v1/password", Router.Access.USER, this::changePassword);

        router.add("GET", "/api/v1/ping", Router.Access.PUBLIC, this::ping);
        router.add("GET", "/api/v1/health", Router.Access.USER, this::health);
        router.add("GET", "/api/v1/status", Router.Access.USER, this::status);
        router.add("GET", "/api/v1/snapshots", Router.Access.USER, this::snapshots);
        router.add("GET", "/api/v1/snapshots/{repository}/{snapshot}", Router.Access.USER, this::snapshot);
        router.add("GET", "/api/v1/tasks", Router.Access.USER, this::tasks);
        router.add("GET", "/api/v1/tasks/{task}", Router.Access.USER, this::task);
        router.add("GET", "/api/v1/audit", Router.Access.USER, this::audit);
        router.add("GET", "/api/v1/config", Router.Access.USER, this::getConfig);

        router.add("POST", "/api/v1/backups", Router.Access.ADMIN, this::createBackup);
        router.add("POST", "/api/v1/snapshots/{repository}/{snapshot}/verify", Router.Access.ADMIN, this::verify);
        router.add("POST", "/api/v1/confirmations", Router.Access.ADMIN, this::issueConfirmation);
        router.add("DELETE", "/api/v1/snapshots/{repository}/{snapshot}", Router.Access.ADMIN, this::delete);
        router.add("POST", "/api/v1/snapshots/{repository}/{snapshot}/restore", Router.Access.ADMIN, this::restore);
        router.add("POST", "/api/v1/tasks/{task}/cancel", Router.Access.ADMIN, this::cancel);
        router.add("POST", "/api/v1/messages", Router.Access.ADMIN, this::sendMessage);
        router.add("POST", "/api/v1/config", Router.Access.ADMIN, this::updateConfig);

        router.add("GET", "/api/v1/events", Router.Access.USER, this::events);
    }

    private void login(Request request, SessionStore.Session ignored) throws Exception {
        Map<String, Object> body = object(request);
        String username = requiredString(body, "username", 64);
        char[] password = requiredString(body, "password", 256).toCharArray();
        try {
            AuthService.Login login = auth.login(request.remoteAddress(), username, password);
            setCookie(request, login.token());
            request.sendJson(200, sessionView(login.session()), true);
        } finally {
            Tokens.wipe(password);
        }
    }

    private void ping(Request request, SessionStore.Session ignored) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("time", System.currentTimeMillis());
        request.sendJson(200, body, true);
    }

    private void currentSession(Request request, SessionStore.Session ignored) throws Exception {
        Optional<SessionStore.Session> session = current(request);
        if (session.isEmpty()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("authenticated", false);
            view.put("bootstrapRequired", auth.bootstrapRequired());
            view.put("enrollmentActive", auth.bootstrapRequired() && auth.enrollment() != null
                && auth.enrollment().active());
            view.put("enrollmentTokenRequired", auth.enrollmentTokenRequired());
            view.put("uiVersion", uiVersion);
            request.sendJson(200, view, true);
            return;
        }
        request.sendJson(200, sessionView(session.orElseThrow()), true);
    }

    private void logout(Request request, SessionStore.Session session) throws Exception {
        request.cookie(AuthService.COOKIE).ifPresent(auth::logout);
        clearCookie(request);
        request.sendEmpty(204);
    }

    private void bootstrap(Request request, SessionStore.Session ignored) throws Exception {
        Map<String, Object> body = object(request);
        String token = auth.enrollmentTokenRequired()
            ? requiredString(body, "token", 256)
            : optionalString(body, "token", 256);
        String username = requiredString(body, "username", 64);
        char[] password = requiredString(body, "password", 256).toCharArray();
        try {
            AuthService.Login login = auth.bootstrap(token, username, password);
            setCookie(request, login.token());
            request.sendJson(200, sessionView(login.session()), true);
        } finally {
            Tokens.wipe(password);
        }
    }

    private void changePassword(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = object(request);
        char[] current = requiredString(body, "currentPassword", 256).toCharArray();
        char[] next = requiredString(body, "newPassword", 256).toCharArray();
        try {
            auth.changePassword(session, current, next);
        } finally {
            Tokens.wipe(current);
            Tokens.wipe(next);
        }
        clearCookie(request);
        request.sendEmpty(204);
    }

    private void health(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("ok", true);
        view.put("backendAvailable", port.available());
        view.put("serverTime", Instant.now().toString());
        view.put("streamClients", stream.clientCount());
        request.sendJson(200, view, true);
    }

    private void status(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> view = new LinkedHashMap<>();
        BackupPort.ServiceStatus status = facade.await(port.status(), "status query");
        view.put("status", Views.status(status));
        view.put("capabilities", capabilitiesView());
        try {
            BackupPort.Version version = facade.await(port.version(), "version query");
            view.put("version", Views.version(version));
        } catch (PortException e) {
            view.put("version", null);
            view.put("versionError", e.code());
        }
        try {
            Map<String, Object> mods = new LinkedHashMap<>();
            for (BackupPort.ModInfo info : facade.await(port.mods(), "mod info query")) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", info.id());
                item.put("name", info.name());
                item.put("version", info.version());
                mods.put(info.id(), item);
            }
            view.put("mods", mods);
        } catch (PortException e) {
            view.put("mods", Map.of());
        }
        view.put("repositories", repositoriesView());
        view.put("game", Views.gameStatus(port.gameStatus()));
        view.put("auditSupported", port.auditEventsSupported());
        view.put("backendAvailable", port.available());
        view.put("server", serverInfo.get());
        view.put("integration", Map.of(
            "sourceId", config.integration().sourceId(),
            "restoreTargetId", config.integration().restoreTargetId()));
        request.sendJson(200, view, true);
    }

    private List<Map<String, Object>> repositoriesView() {
        try {
            List<BackupPort.Repository> repositories = facade.await(port.repositories(), "repository query");
            List<Map<String, Object>> items = new ArrayList<>();
            for (BackupPort.Repository repository : repositories) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", repository.id());
                item.put("displayName", repository.displayName());
                items.add(item);
            }
            return items;
        } catch (PortException e) {
            return List.of();
        }
    }

    private Map<String, Object> capabilitiesView() {
        Map<String, Object> view = new LinkedHashMap<>();
        facade.capabilities().forEach((kind, availability) -> view.put(kind, availability.name()));
        return view;
    }

    private void snapshots(Request request, SessionStore.Session session) throws Exception {
        int limit = request.queryInt("limit", 1, MAX_PAGE).orElse(DEFAULT_PAGE);
        String cursor = request.query("cursor").orElse(null);
        String repository = request.query("repository").orElseGet(() -> {
            try {
                return facade.repository();
            } catch (PortException e) {
                return null;
            }
        });
        if (repository == null || repository.isBlank()) throw ApiError.unavailable("backend_unavailable");
        BackupPort.SnapshotPage page = facade.await(port.snapshots(repository, limit, cursor), "snapshot list");
        List<Map<String, Object>> items = page.items().stream().map(Views::snapshot).toList();
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("next", page.nextCursor());
        extra.put("repositoryId", repository);
        streamArray(request, "items", items, extra);
    }

    private void snapshot(Request request, SessionStore.Session session) throws Exception {
        String repository = requiredParameter(request, "repository");
        String snapshotId = requiredParameter(request, "snapshot");
        Optional<BackupPort.Snapshot> found = facade.await(port.snapshot(repository, snapshotId), "snapshot detail");
        if (found.isEmpty()) throw ApiError.notFound("snapshot_not_found");
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("snapshot", Views.snapshot(found.orElseThrow()));
        view.put("capabilities", capabilitiesView());
        request.sendJson(200, view, true);
    }

    private void tasks(Request request, SessionStore.Session session) throws Exception {
        int limit = request.queryInt("limit", 1, MAX_PAGE).orElse(DEFAULT_PAGE);
        String cursor = request.query("cursor").orElse(null);
        BackupPort.TaskPage page = facade.await(port.tasks(limit, cursor), "task list");
        List<Map<String, Object>> items = page.items().stream().map(Views::task).toList();
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("next", page.nextCursor());
        streamArray(request, "items", items, extra);
    }

    private void task(Request request, SessionStore.Session session) throws Exception {
        String taskId = requiredParameter(request, "task");
        Optional<BackupPort.TaskInfo> found = facade.await(port.task(taskId), "task lookup");
        if (found.isEmpty()) throw ApiError.notFound("task_not_found");
        request.sendJson(200, Views.task(found.orElseThrow()), true);
    }

    private void streamArray(Request request, String field, List<?> items, Map<String, Object> extra)
        throws IOException {
        request.securityHeaders(true);
        Writer out = request.beginStream(200, "application/json; charset=utf-8");
        out.write('{');
        out.write('"');
        out.write(field);
        out.write("\":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) out.write(',');
            Json.write(items.get(i), out);
        }
        out.write(']');
        for (Map.Entry<String, Object> entry : extra.entrySet()) {
            out.write(',');
            Json.write(entry.getKey(), out);
            out.write(':');
            Json.write(entry.getValue(), out);
        }
        out.write('}');
        out.flush();
    }

    private void createBackup(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = object(request);
        String mode = optionalString(body, "mode", 32);
        String note = optionalString(body, "note", 512);
        String baseline = optionalString(body, "baseline", 128);
        String requestedRepo = optionalString(body, "repositoryId", 128);
        facade.requireCapability("BACKUP");
        String repository = (requestedRepo != null && !requestedRepo.isBlank()) ? requestedRepo : facade.repository();
        String source = config.integration().sourceId();
        if (source == null || source.isBlank()) throw ApiError.badRequest("source_not_configured");
        BackupPort.Command command = new BackupPort.Command.Backup(repository, source, note,
            mode == null ? "CONFIGURED" : mode.toUpperCase(Locale.ROOT), baseline);
        respondSubmission(request, session, "backup", command);
    }

    private void verify(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = optionalObject(request);
        String level = optionalString(body, "level", 16);
        String repository = requiredParameter(request, "repository");
        String snapshotId = requiredParameter(request, "snapshot");
        facade.requireCapability("VERIFY");
        BackupPort.Command command = new BackupPort.Command.Verify(repository, snapshotId,
            level == null ? "FULL" : level.toUpperCase(Locale.ROOT));
        respondSubmission(request, session, "verify:" + snapshotId, command);
    }

    private void delete(Request request, SessionStore.Session session) throws Exception {
        String repository = requiredParameter(request, "repository");
        String snapshotId = requiredParameter(request, "snapshot");
        confirmations.consume(request.header("X-Confirm-Token"), session.id(), "delete", repository, snapshotId);
        facade.requireCapability("DELETE");
        respondSubmission(request, session, "delete:" + snapshotId,
            new BackupPort.Command.Delete(repository, snapshotId));
    }

    private void restore(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = optionalObject(request);
        String target = optionalString(body, "targetId", 128);
        if (target == null || target.isBlank()) target = config.integration().restoreTargetId();
        String repository = requiredParameter(request, "repository");
        String snapshotId = requiredParameter(request, "snapshot");
        Confirmations.Entry entry = confirmations.consume(request.header("X-Confirm-Token"), session.id(),
            "restore", repository, snapshotId);
        if (entry.targetId() != null && !entry.targetId().isBlank() && !entry.targetId().equals(target)) {
            throw new ApiError(422, "confirmation_mismatch", "Confirmation was issued for another restore target");
        }
        facade.requireCapability("RESTORE");
        respondSubmission(request, session, "restore:" + snapshotId,
            new BackupPort.Command.Restore(repository, snapshotId, target));
    }

    private void issueConfirmation(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = object(request);
        String action = requiredString(body, "action", 16).toLowerCase(Locale.ROOT);
        if (!action.equals("delete") && !action.equals("restore")) {
            throw ApiError.badRequest("invalid_action");
        }
        String snapshotId = requiredString(body, "snapshotId", 128);
        String repository = optionalString(body, "repositoryId", 128);
        if (repository == null || repository.isBlank()) repository = facade.repository();
        String target = optionalString(body, "targetId", 128);
        boolean exists = facade.await(facade.snapshotExists(repository, snapshotId), "snapshot lookup");
        if (!exists) throw ApiError.notFound("snapshot_not_found");
        String token = confirmations.issue(session.id(), action, repository, snapshotId,
            action.equals("restore") ? (target == null || target.isBlank()
                ? config.integration().restoreTargetId() : target) : null);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("token", token);
        view.put("action", action);
        view.put("repositoryId", repository);
        view.put("snapshotId", snapshotId);
        view.put("expiresInSeconds", 120);
        request.sendJson(200, view, true);
    }

    private void cancel(Request request, SessionStore.Session session) throws Exception {
        String taskId = requiredParameter(request, "task");
        String outcome = port.cancel(taskId);
        int status = switch (outcome) {
            case "REQUESTED" -> 202;
            case "NOT_AVAILABLE" -> 404;
            default -> 409;
        };
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("taskId", taskId);
        view.put("status", outcome);
        request.sendJson(status, view, true);
    }

    private void respondSubmission(Request request, SessionStore.Session session, String scope,
                                   BackupPort.Command command) throws Exception {
        String key = request.header("Idempotency-Key");
        String scoped = session.id() + "|" + scope;
        Optional<BackupPort.SubmitOutcome> cached = idempotency.lookup(scoped, key);
        BackupPort.SubmitOutcome outcome;
        if (cached.isPresent()) {
            outcome = cached.orElseThrow();
        } else {
            outcome = facade.submit(command, session.username());
            idempotency.store(scoped, key, outcome);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("taskId", outcome.taskId());
        view.put("accepted", outcome.accepted());
        view.put("duplicate", cached.isPresent());
        request.sendJson(202, view, true);
    }

    private void events(Request request, SessionStore.Session session) throws Exception {
        String cookie = request.cookie(AuthService.COOKIE).orElse(null);
        TaskStream.Client client;
        try {
            client = stream.attach();
        } catch (PortException e) {
            throw new ApiError(503, e.code(), "Task event stream is unavailable");
        }
        try {
            request.setHeader("Cache-Control", "no-store");
            request.setHeader("Connection", "keep-alive");
            request.setHeader("X-Accel-Buffering", "no");
            Writer out = request.beginStream(200, "text/event-stream; charset=utf-8");
            out.write("retry: 3000\n\n");
            out.flush();
            while (!client.closed()) {
                // A short poll interval doubles as disconnect detection and proxy keepalive.
                String frame = client.next(2_000);
                if (frame == null) {
                    out.write(": keepalive\n\n");
                    out.flush();
                    if (!stillAuthenticated(cookie)) {
                        out.write(TaskStream.frame("stream", Map.of("stream", "session-expired")));
                        out.flush();
                        break;
                    }
                    continue;
                }
                if (frame.equals(TaskStream.Client.overflowMarker())) {
                    out.write(TaskStream.frame("stream", Map.of("stream", "overflow")));
                    out.flush();
                    break;
                }
                out.write(frame);
                out.flush();
            }
        } catch (IOException disconnected) {
            //
        } finally {
            stream.detach(client);
        }
    }

    private boolean stillAuthenticated(String cookie) {
        return cookie != null && sessions.lookup(cookie).isPresent();
    }

    private Map<String, Object> sessionView(SessionStore.Session session) {
        Config.Session settings = config.authentication().session();
        long seconds = Math.min(settings.idleTimeoutSeconds(), settings.maxLifetimeSeconds());
        return Views.session(session, session.csrfToken(), session.username(), session.role().id(),
            Instant.now().plusSeconds(seconds));
    }

    private Optional<SessionStore.Session> current(Request request) {
        return request.cookie(AuthService.COOKIE).flatMap(auth::authenticate);
    }

    private static void setCookie(Request request, String token) {
        StringBuilder cookie = new StringBuilder();
        cookie.append(AuthService.COOKIE).append('=').append(token).append("; Path=/; HttpOnly; SameSite=Strict");
        if (request.secure()) cookie.append("; Secure");
        request.setHeader("Set-Cookie", cookie.toString());
    }

    private static void clearCookie(Request request) {
        StringBuilder cookie = new StringBuilder();
        cookie.append(AuthService.COOKIE).append("=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
        if (request.secure()) cookie.append("; Secure");
        request.setHeader("Set-Cookie", cookie.toString());
    }

    private static String requiredParameter(Request request, String name) throws ApiError {
        String value = request.pathParameter(name);
        if (value == null || value.isBlank() || value.length() > 256) throw ApiError.badRequest("invalid_request");
        return value;
    }

    private Map<String, Object> object(Request request) throws IOException, ApiError {
        try {
            Object parsed = request.jsonBody();
            if (!(parsed instanceof Map<?, ?> map)) throw ApiError.badRequest("invalid_request");
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> result.put(String.valueOf(key), value));
            return result;
        } catch (Request.PayloadTooLargeException e) {
            throw ApiError.payloadTooLarge();
        } catch (ParseException e) {
            throw new ApiError(400, "invalid_json", "Request body is not valid JSON");
        }
    }

    private Map<String, Object> optionalObject(Request request) throws IOException, ApiError {
        if (request.body().length == 0) return Map.of();
        return object(request);
    }

    private static String requiredString(Map<String, Object> body, String key, int maxLength) throws ApiError {
        Object value = body.get(key);
        if (!(value instanceof String text) || text.isBlank() || text.length() > maxLength) {
            throw new ApiError(400, "invalid_request", "Field '" + key + "' is required");
        }
        return text;
    }

    private static String optionalString(Map<String, Object> body, String key, int maxLength) throws ApiError {
        Object value = body.get(key);
        if (value == null) return null;
        if (!(value instanceof String text) || text.length() > maxLength) {
            throw new ApiError(400, "invalid_request", "Field '" + key + "' is invalid");
        }
        return text;
    }

    private void audit(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("supported", port.auditEventsSupported());
        view.put("config", Map.of(
            "command", config.audit().command(),
            "operation", config.audit().operation(),
            "apiCall", config.audit().apiCall(),
            "apiBlacklist", List.copyOf(config.audit().apiBlacklist()),
            "persist", config.audit().persist()));
        view.put("items", port.auditEvents().stream().map(Views::auditEvent).toList());
        request.sendJson(200, view, true);
    }

    private void sendMessage(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = object(request);
        String target = optionalString(body, "target", 32);
        String message = requiredString(body, "message", 256);
        boolean sent = port.sendMessage(target == null ? "PLAYERS" : target, message);
        request.sendJson(200, Map.of("ok", sent), true);
    }

    private void getConfig(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> view = new LinkedHashMap<>();
        Map<String, Object> core = new LinkedHashMap<>();
        try {
            core.put("available", true);
            core.put("entries", facade.await(port.configuration(), "core configuration"));
        } catch (PortException e) {
            core.put("available", false);
            core.put("error", e.code());
            core.put("entries", Map.of());
        }
        view.put("core", core);

        String backendId = null;
        try {
            backendId = facade.await(port.status(), "status for config").backend();
        } catch (PortException ignored) {
        }
        Map<String, Object> backend = new LinkedHashMap<>();
        backend.put("backendId", backendId);
        if (backendId != null && !backendId.isBlank()) {
            try {
                backend.put("available", true);
                backend.put("entries", facade.await(port.backendConfiguration(backendId), "backend configuration"));
            } catch (PortException e) {
                backend.put("available", false);
                backend.put("error", e.code());
                backend.put("entries", Map.of());
            }
        } else {
            backend.put("available", false);
            backend.put("error", "backend_unavailable");
            backend.put("entries", Map.of());
        }
        view.put("backend", backend);
        request.sendJson(200, view, true);
    }

    private void updateConfig(Request request, SessionStore.Session session) throws Exception {
        Map<String, Object> body = object(request);
        String scope = requiredString(body, "scope", 16);
        String key = requiredString(body, "key", 128);
        String value = requiredString(body, "value", 512);
        if ("core".equals(scope)) {
            facade.await(port.updateConfiguration(key, value), "update configuration");
        } else if ("backend".equals(scope)) {
            String backendId = requiredString(body, "backend", 128);
            facade.await(port.updateBackendConfiguration(backendId, key, value), "update backend configuration");
        } else {
            throw ApiError.badRequest("invalid_request");
        }
        request.sendJson(200, Map.of("ok", true), true);
    }
}
