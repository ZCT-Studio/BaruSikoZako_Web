// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.http.ApiError;
import io.github.zct_studio.barusikozako_web.http.HttpRuntime;
import io.github.zct_studio.barusikozako_web.http.Request;
import io.github.zct_studio.barusikozako_web.http.Router;
import io.github.zct_studio.barusikozako_web.http.StaticAssets;
import io.github.zct_studio.barusikozako_web.port.PortException;
import io.github.zct_studio.barusikozako_web.security.SessionStore;
import io.github.zct_studio.barusikozako_web.util.Json;
import io.github.zct_studio.barusikozako_web.util.Log;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

public final class WebHandler implements HttpHandler {
    private static final String STREAM_PATH = "/api/v1/events";

    private final Router router;
    private final StaticAssets assets;
    private final AuthService auth;
    private final Config config;
    private volatile HttpRuntime runtime;

    public WebHandler(Router router, StaticAssets assets, AuthService auth, Config config) {
        this.router = router;
        this.assets = assets;
        this.auth = auth;
        this.config = config;
    }

    public void bind(HttpRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public void handle(HttpExchange exchange) {
        HttpRuntime current = runtime;
        boolean stream = exchange.getRequestURI().getPath().equals(STREAM_PATH);
        if (current == null || !current.admission(stream)) {
            rejectBusy(exchange, stream);
            return;
        }
        Request request = null;
        try {
            request = new Request(exchange, current.secure());
            request.limitBody(config.server().maxBodyBytes());
            // Applied before routing so static pages, API payloads and errors all carry them.
            request.securityHeaders(false);
            route(request);
        } catch (Request.PayloadTooLargeException e) {
            respond(request, exchange, ApiError.payloadTooLarge());
        } catch (ApiError e) {
            respond(request, exchange, e);
        } catch (PortException e) {
            respond(request, exchange, fromPort(e));
        } catch (IllegalArgumentException e) {
            respond(request, exchange, ApiError.badRequest("invalid_request"));
        } catch (IOException e) {
            if (request == null || !request.responded()) {
                Log.warn("Request failed before the response started: {0}", e.getClass().getSimpleName());
                respond(request, exchange, new ApiError(500, "internal_error", "Request failed"));
            }
        } catch (Throwable e) {
            Log.error("Unhandled failure while serving a request", e);
            respond(request, exchange, new ApiError(500, "internal_error", "Unexpected server error"));
        } finally {
            current.release(stream);
            try {
                exchange.close();
            } catch (RuntimeException ignored) {
                //
            }
        }
    }

    private void route(Request request) throws Exception {
        List<String> segments = request.pathSegments();
        boolean api = segments.size() >= 2 && segments.get(0).equals("api");
        if (!api) {
            assets.serve(request, request.path());
            return;
        }
        Router.Match match = router.match(request.method(), segments);
        if (match == null) {
            Optional<String> allowed = router.allowedMethods(segments);
            if (allowed.isPresent()) {
                request.setHeader("Allow", allowed.orElseThrow());
                throw new ApiError(405, "method_not_allowed", "Method is not allowed for this route");
            }
            throw ApiError.notFound("not_found");
        }
        request.pathParameters(match.parameters());
        boolean safe = request.method().equals("GET") || request.method().equals("HEAD");

        SessionStore.Session session = null;
        if (match.access() != Router.Access.PUBLIC) {
            session = request.cookie(AuthService.COOKIE)
                .flatMap(auth::authenticate)
                .orElseThrow(ApiError::unauthorized);
            if (!Router.allows(session.role(), match.access())) {
                throw ApiError.forbidden("forbidden");
            }
            if (!safe) requireCsrf(request, session);
        }
        if (!safe) requireSameOrigin(request);
        match.handler().handle(request, session);
        if (!request.responded()) request.sendEmpty(204);
    }

    private static void requireCsrf(Request request, SessionStore.Session session) throws ApiError {
        String token = request.header("X-CSRF-Token");
        if (!Tokens.constantEquals(token, session.csrfToken())) {
            throw new ApiError(403, "csrf_failed", "Missing or invalid CSRF token");
        }
    }

    private static void requireSameOrigin(Request request) throws ApiError {
        String origin = request.header("Origin");
        if (origin == null) return;
        if (origin.equalsIgnoreCase("null")) throw ApiError.forbidden("origin_rejected");
        URI uri;
        try {
            uri = new URI(origin);
        } catch (URISyntaxException e) {
            throw ApiError.forbidden("origin_rejected");
        }
        String host = request.header("Host");
        String originHost = uri.getHost();
        if (host == null || originHost == null) throw ApiError.forbidden("origin_rejected");
        if (!originHost.equalsIgnoreCase(stripPort(host))) throw ApiError.forbidden("origin_rejected");
        int originPort = uri.getPort();
        int hostPort = portOf(host);
        int defaultPort = request.secure() ? 443 : 80;
        if (originPort != -1) {
            if (hostPort != -1 && originPort != hostPort) throw ApiError.forbidden("origin_rejected");
            if (hostPort == -1 && originPort != defaultPort) throw ApiError.forbidden("origin_rejected");
        }
    }

    private static String stripPort(String host) {
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            return close > 0 ? host.substring(1, close) : host;
        }
        int colon = host.lastIndexOf(':');
        return colon < 0 ? host : host.substring(0, colon);
    }

    private static int portOf(String host) {
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close < 0 || close + 1 >= host.length() || host.charAt(close + 1) != ':') return -1;
            return parsePort(host.substring(close + 2));
        }
        int colon = host.lastIndexOf(':');
        if (colon < 0 || colon == host.length() - 1) return -1;
        return parsePort(host.substring(colon + 1));
    }

    private static int parsePort(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static ApiError fromPort(PortException failure) {
        return switch (failure.code()) {
            case "backend_unavailable" -> ApiError.unavailable("backend_unavailable");
            case "backend_timeout" -> new ApiError(503, "backend_timeout", "The backup service did not answer in time");
            case "backend_busy" -> new ApiError(503, "backend_busy", "The backup service is saturated");
            case "backend_forbidden" -> new ApiError(403, "backend_forbidden", "The backup service denied the request");
            case "backend_unsupported" -> ApiError.unsupported("backend_unsupported");
            case "backend_rejected" -> new ApiError(400, "invalid_request", failure.getMessage());
            default -> new ApiError(500, "backend_internal", "The backup service failed");
        };
    }

    private static void respond(Request request, HttpExchange exchange, ApiError error) {
        try {
            if (request != null) {
                if (request.responded()) return;
                if (error.retryAfterSeconds() > 0) {
                    request.setHeader("Retry-After", Long.toString(error.retryAfterSeconds()));
                }
                request.sendJson(error.status(), Views.error(error.code(), error.getMessage()), true);
                return;
            }
            String body = encode(error);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            if (error.retryAfterSeconds() > 0) {
                exchange.getResponseHeaders().set("Retry-After", Long.toString(error.retryAfterSeconds()));
            }
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(error.status(), payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        } catch (IOException e) {
            Log.debug(() -> "Unable to write error response: " + e.getClass().getSimpleName());
        }
    }

    private static String encode(ApiError error) {
        try {
            StringBuilder text = new StringBuilder(128);
            Json.write(Views.error(error.code(), error.getMessage()), text);
            return text.toString();
        } catch (IOException e) {
            return "{\"error\":{\"code\":\"internal_error\"}}";
        }
    }

    private static void rejectBusy(HttpExchange exchange, boolean stream) {
        try (exchange) {
            String code = stream ? "stream_capacity" : "server_busy";
            String body = "{\"error\":{\"code\":\"" + code
                    + "\",\"message\":\"Server is at its concurrency limit\"}}";
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Retry-After", "5");
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        } catch (IOException e) {
            Log.debug(() -> "Unable to reject a busy request: " + e.getClass().getSimpleName());
        }
    }
}
