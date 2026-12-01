// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.http;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import io.github.zct_studio.barusikozako_web.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class Request {
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_QUERY_PARAMETERS = 32;
    private static final int MAX_COOKIE_BYTES = 4096;

    public static final class PayloadTooLargeException extends IOException {
        public PayloadTooLargeException(String message) { super(message); }
    }

    private final HttpExchange exchange;
    private final boolean secure;
    private final Map<String, List<String>> query = new HashMap<>();
    private final Map<String, String> cookies = new HashMap<>();
    private final List<String> pathSegments;
    private Map<String, String> pathParameters = Map.of();
    private int maxBodyHint = 8192;
    private byte[] body;
    private boolean responded;

    public Request(HttpExchange exchange, boolean secure) throws IOException {
        this.exchange = exchange;
        this.secure = secure;
        parseQuery(exchange.getRequestURI().getRawQuery());
        parseCookies(exchange.getRequestHeaders().getFirst("Cookie"));
        this.pathSegments = splitPath(exchange.getRequestURI().getRawPath());
    }

    public void limitBody(int maxBytes) {
        this.maxBodyHint = maxBytes;
    }

    public int bodyLimit() { return maxBodyHint; }

    public String method() { return exchange.getRequestMethod().toUpperCase(Locale.ROOT); }

    public String path() { return exchange.getRequestURI().getPath(); }

    public List<String> pathSegments() { return pathSegments; }

    public void pathParameters(Map<String, String> parameters) {
        this.pathParameters = Map.copyOf(parameters);
    }

    public String pathParameter(String name) {
        return pathParameters.get(name);
    }

    public boolean secure() { return secure; }

    public String remoteAddress() {
        var address = exchange.getRemoteAddress();
        if (address == null || address.getAddress() == null) return "unknown";
        return address.getAddress().getHostAddress();
    }

    public String header(String name) {
        String value = exchange.getRequestHeaders().getFirst(name);
        if (value == null) return null;
        return value.length() > MAX_HEADER_BYTES ? null : value;
    }

    public Optional<String> query(String name) {
        List<String> values = query.get(name);
        return values == null || values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
    }

    public Optional<Integer> queryInt(String name, int min, int max) {
        return query(name).flatMap(raw -> {
            try {
                int value = Integer.parseInt(raw);
                return value >= min && value <= max ? Optional.of(value) : Optional.empty();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        });
    }

    public Optional<String> cookie(String name) {
        return Optional.ofNullable(cookies.get(name));
    }

    public byte[] body() throws IOException {
        if (body != null) return body;
        long declared = parseContentLength(header("Content-Length"));
        if (declared > maxBodyHint) throw new PayloadTooLargeException("body exceeds " + maxBodyHint + " bytes");
        try (InputStream in = exchange.getRequestBody()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.min(maxBodyHint, 1024));
            byte[] chunk = new byte[1024];
            int total = 0;
            int read;
            while ((read = in.read(chunk)) != -1) {
                total += read;
                if (total > maxBodyHint) throw new PayloadTooLargeException("body exceeds " + maxBodyHint + " bytes");
                buffer.write(chunk, 0, read);
            }
            body = buffer.toByteArray();
        }
        return body;
    }

    public String bodyText() throws IOException {
        return new String(body(), StandardCharsets.UTF_8);
    }

    public Object jsonBody() throws IOException, Json.ParseException {
        return Json.parse(bodyText(), maxBodyHint);
    }

    public void securityHeaders(boolean noStore) {
        Headers headers = exchange.getResponseHeaders();
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Cross-Origin-Opener-Policy", "same-origin");
        headers.set("Permissions-Policy", "geolocation=(), microphone=(), camera=()");
        headers.set("Content-Security-Policy",
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
                + "font-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; "
                + "form-action 'self'; object-src 'none'");
        if (secure) headers.set("Strict-Transport-Security", "max-age=31536000");
        if (noStore) headers.set("Cache-Control", "no-store, no-cache, must-revalidate");
    }

    public void setHeader(String name, String value) {
        exchange.getResponseHeaders().set(name, value);
    }

    public void addHeader(String name, String value) {
        exchange.getResponseHeaders().add(name, value);
    }

    public void sendBytes(int status, String contentType, byte[] payload) throws IOException {
        if (responded) return;
        responded = true;
        exchange.getResponseHeaders().set("Content-Type", contentType);
        if (payload.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    public void sendJson(int status, Object value) throws IOException {
        sendJson(status, value, false);
    }

    public void sendJson(int status, Object value, boolean noStore) throws IOException {
        if (noStore) securityHeaders(true);
        StringBuilder text = new StringBuilder(256);
        Json.write(value, text);
        sendBytes(status, "application/json; charset=utf-8", text.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void sendEmpty(int status) throws IOException {
        if (responded) return;
        responded = true;
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    public void sendError(int status, String code, String message) throws IOException {
        Map<String, Object> payload = new HashMap<>();
        payload.put("error", Map.of("code", code, "message", message == null ? code : message));
        sendJson(status, payload, true);
    }

    public Writer beginStream(int status, String contentType) throws IOException {
        if (responded) throw new IllegalStateException("response already sent");
        responded = true;
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, 0);
        return new OutputStreamWriter(exchange.getResponseBody(), StandardCharsets.UTF_8);
    }

    public HttpExchange exchange() { return exchange; }

    public boolean responded() { return responded; }

    public void close() {
        exchange.close();
    }

    private void parseQuery(String raw) {
        if (raw == null || raw.isEmpty()) return;
        int count = 0;
        for (String pair : raw.split("&")) {
            if (++count > MAX_QUERY_PARAMETERS) break;
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            query.computeIfAbsent(decode(name), ignored -> new ArrayList<>()).add(decode(value));
        }
    }

    private void parseCookies(String header) {
        if (header == null || header.isEmpty() || header.length() > MAX_COOKIE_BYTES) return;
        for (String part : header.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
                value = value.substring(1, value.length() - 1);
            }
            if (!name.isEmpty()) cookies.putIfAbsent(name, value);
        }
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    private static long parseContentLength(String value) {
        if (value == null) return -1;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static List<String> splitPath(String rawPath) {
        List<String> segments = new ArrayList<>();
        if (rawPath == null || rawPath.isEmpty()) return segments;
        for (String segment : rawPath.split("/")) {
            if (segment.isEmpty()) continue;
            String decoded = decode(segment);
            if (decoded.indexOf('/') >= 0 || decoded.indexOf('\\') >= 0 || decoded.equals("..")
                || decoded.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("invalid path segment");
            }
            segments.add(decoded);
        }
        return List.copyOf(segments);
    }
}
