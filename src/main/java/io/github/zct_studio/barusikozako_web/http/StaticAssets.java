// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.http;

import io.github.zct_studio.barusikozako_web.util.Log;
import io.github.zct_studio.barusikozako_web.util.Tokens;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Static resources are loaded from the JAR once at startup and kept as immutable
 * byte arrays with a precomputed ETag. Total size is bounded; there is no growing cache.
 */
public final class StaticAssets {
    private static final long MAX_TOTAL_BYTES = 8L * 1024 * 1024;
    private static final int GZIP_THRESHOLD = 1024;
    private static final String INDEX_RESOURCE = "web/index.txt";

    private static final class Asset {
        private final byte[] content;
        private final String contentType;
        private final String etag;
        private volatile byte[] gzip;

        private Asset(byte[] content, String contentType) {
            this.content = content;
            this.contentType = contentType;
            this.etag = "\"" + Tokens.hex(Tokens.sha256(content)).substring(0, 16) + "\"";
        }
    }

    private final Map<String, Asset> assets;

    private StaticAssets(Map<String, Asset> assets) { this.assets = assets; }

    public static StaticAssets load() throws IOException {
        Map<String, Asset> loaded = new LinkedHashMap<>();
        List<String> index = readIndex();
        long total = 0;
        for (String path : index) {
            String normalised = path.startsWith("/") ? path.substring(1) : path;
            if (normalised.isBlank() || normalised.contains("..")) continue;
            try (InputStream in = StaticAssets.class.getClassLoader().getResourceAsStream("web/" + normalised)) {
                if (in == null) {
                    Log.warn("Static asset listed but missing: {0}", normalised);
                    continue;
                }
                byte[] content = in.readAllBytes();
                total += content.length;
                if (total > MAX_TOTAL_BYTES) throw new IOException("static assets exceed the size budget");
                loaded.put(normalised, new Asset(content, contentType(normalised)));
            }
        }
        if (!loaded.containsKey("index.html")) throw new IOException("web/index.html is missing from the jar");
        Log.info("Loaded {0} static assets ({1} KiB)", loaded.size(), total / 1024);
        return new StaticAssets(Map.copyOf(loaded));
    }

    private static List<String> readIndex() throws IOException {
        try (InputStream in = StaticAssets.class.getClassLoader().getResourceAsStream(INDEX_RESOURCE)) {
            if (in == null) throw new IOException("missing resource " + INDEX_RESOURCE);
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return text.lines().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
        }
    }

    public boolean has(String path) { return assets.containsKey(path); }

    public int size() { return assets.size(); }

    /**
     * Serves the requested document or asset. Unknown document paths fall back to the
     * single page shell so client-side routing works; unknown asset paths return 404.
     */
    public void serve(Request request, String path) throws IOException {
        String normalised = path.startsWith("/") ? path.substring(1) : path;
        if (normalised.isEmpty()) normalised = "index.html";
        Asset asset = assets.get(normalised);
        boolean document = asset != null && normalised.endsWith(".html");
        if (asset == null) {
            if (normalised.startsWith("assets/") || normalised.contains(".")) {
                request.sendError(404, "not_found", "Resource not found");
                return;
            }
            asset = assets.get("index.html");
            document = true;
            normalised = "index.html";
        }
        if (request.method().equals("HEAD")) {
            request.setHeader("ETag", asset.etag);
            request.setHeader("Cache-Control", "no-cache");
            request.setHeader("Content-Type", asset.contentType);
            request.sendEmpty(200);
            return;
        }
        String ifNoneMatch = request.header("If-None-Match");
        if (ifNoneMatch != null && ifNoneMatch.contains(asset.etag)) {
            request.setHeader("ETag", asset.etag);
            request.setHeader("Cache-Control", "no-cache");
            request.sendEmpty(304);
            return;
        }
        byte[] payload = asset.content;
        boolean gzip = asset.content.length >= GZIP_THRESHOLD && acceptsGzip(request);
        if (gzip) payload = gzip(asset);
        request.setHeader("ETag", asset.etag);
        request.setHeader("Cache-Control", "no-cache");
        request.setHeader("Content-Encoding", gzip ? "gzip" : "identity");
        request.setHeader("Vary", "Accept-Encoding");
        request.sendBytes(200, document ? "text/html; charset=utf-8" : asset.contentType, payload);
    }

    private static boolean acceptsGzip(Request request) {
        String header = request.header("Accept-Encoding");
        return header != null && header.toLowerCase(Locale.ROOT).contains("gzip");
    }

    private static byte[] gzip(Asset asset) throws IOException {
        byte[] cached = asset.gzip;
        if (cached != null) return cached;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(asset.content.length / 2 + 64);
        try (GZIPOutputStream out = new GZIPOutputStream(buffer)) {
            out.write(asset.content);
        }
        byte[] compressed = buffer.toByteArray();
        // Keep the compressed form only when it actually helps.
        if (compressed.length < asset.content.length) asset.gzip = compressed;
        else asset.gzip = asset.content;
        return asset.gzip;
    }

    private static String contentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        Map<String, String> types = new HashMap<>();
        types.put("html", "text/html; charset=utf-8");
        types.put("css", "text/css; charset=utf-8");
        types.put("js", "text/javascript; charset=utf-8");
        types.put("json", "application/json; charset=utf-8");
        types.put("svg", "image/svg+xml");
        types.put("png", "image/png");
        types.put("ico", "image/x-icon");
        types.put("woff2", "font/woff2");
        types.put("txt", "text/plain; charset=utf-8");
        int dot = lower.lastIndexOf('.');
        String type = dot < 0 ? null : types.get(lower.substring(dot + 1));
        return type == null ? "application/octet-stream" : type;
    }
}
