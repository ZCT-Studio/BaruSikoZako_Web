// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.testsupport;

import io.github.zct_studio.barusikozako_web.BaruSikoZako_Web;
import io.github.zct_studio.barusikozako_web.bridge.BackupServicePort;
import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.config.ConfigLoader;
import io.github.zct_studio.barusikozako_web.http.HttpRuntime;
import io.github.zct_studio.barusikozako_web.http.StaticAssets;
import io.github.zct_studio.barusikozako_web.security.BootstrapEnrollment;
import io.github.zct_studio.barusikozako_web.security.PasswordHasher;
import io.github.zct_studio.barusikozako_web.security.RateLimiter;
import io.github.zct_studio.barusikozako_web.security.SessionStore;
import io.github.zct_studio.barusikozako_web.security.UserStore;
import io.github.zct_studio.barusikozako_web.util.Json;
import io.github.zct_studio.barusikozako_web.web.ApiHandlers;
import io.github.zct_studio.barusikozako_web.web.AuthService;
import io.github.zct_studio.barusikozako_web.web.BackupFacade;
import io.github.zct_studio.barusikozako_web.web.Confirmations;
import io.github.zct_studio.barusikozako_web.web.Idempotency;
import io.github.zct_studio.barusikozako_web.web.TaskStream;
import io.github.zct_studio.barusikozako_web.web.WebHandler;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Boots the complete stack over real HTTPS on loopback with a throwaway keystore. Tests
 * therefore exercise TLS, routing, cookies and CSRF exactly as a browser would.
 */
public final class TestEnvironment implements AutoCloseable {
    public static final String ADMIN = "admin";
    public static final String PASSWORD = "CorrectHorse-Battery-9";

    public final Path directory;
    public final Config config;
    public final FakeBackupService fake;
    public final UserStore users;
    public final SessionStore sessions;
    public final AuthService auth;
    public final BackupServicePort port;
    public final BackupFacade facade;
    public final TaskStream stream;
    public final Confirmations confirmations;
    public final Idempotency idempotency;
    public final HttpRuntime runtime;
    public final HttpClient client;
    public final String base;
    public final int portNumber;
    private final String enrollmentToken;
    private final java.util.concurrent.ScheduledExecutorService maintenance;

    public record Reply(int status, String body, java.net.http.HttpHeaders headers) {
        public Map<String, Object> json() {
            try {
                Object parsed = Json.parse(body, 1 << 20);
                if (parsed instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((key, value) -> copy.put(String.valueOf(key), value));
                    return copy;
                }
            } catch (Json.ParseException ignored) {
                // Not JSON; callers usually only need the status.
            }
            return Map.of();
        }

        public String cookie() {
            return headers.firstValue("Set-Cookie")
                .map(value -> value.split(";", 2)[0])
                .map(value -> value.substring(value.indexOf('=') + 1))
                .orElse(null);
        }

        public String header(String name) {
            return headers.firstValue(name).orElse(null);
        }
    }

    public record Auth(String cookie, String csrf) {}

    public static TestEnvironment start(FakeBackupService fake) throws Exception {
        return new TestEnvironment(fake, Map.of(), true);
    }

    /** Overrides are raw YAML lines replacing the generated ones by key. */
    public static TestEnvironment start(FakeBackupService fake, Map<String, String> overrides) throws Exception {
        return new TestEnvironment(fake, overrides, true);
    }

    /** Leaves the user store empty so first-run enrollment can be exercised. */
    public static TestEnvironment startUninitialized(FakeBackupService fake, Map<String, String> overrides)
        throws Exception {
        return new TestEnvironment(fake, overrides, false);
    }

    private TestEnvironment(FakeBackupService fake, Map<String, String> overrides, boolean createAdministrator)
            throws Exception {
        this.directory = Files.createTempDirectory("barusikozako_web-test");
        this.fake = fake;
        this.portNumber = freePort();
        Path keyStore = keyStore();
        Path configFile = directory.resolve("config/barusikozako_web/barusikozako_web.yml");
        Files.createDirectories(configFile.getParent());
        Files.writeString(configFile, yaml(portNumber, keyStore, overrides), StandardCharsets.UTF_8);

        this.config = ConfigLoader.load(configFile);
        this.users = UserStore.open(directory.resolve("config/barusikozako_web/users.json"));
        this.sessions = new SessionStore(config.authentication().session());
        RateLimiter limiter = new RateLimiter(config.authentication().rateLimit().maxAttempts(),
            config.authentication().rateLimit().windowSeconds());
        PasswordHasher hasher = new PasswordHasher(config.authentication().password().algorithm());
        this.auth = new AuthService(config, users, sessions, limiter, hasher);
        // Loopback enrollment mode issues no printable token.
        this.enrollmentToken = auth.prepareEnrollment().map(BootstrapEnrollment.Issued::token).orElse(null);

        this.port = new BackupServicePort(config.integration().queryTimeoutSeconds());
        port.install(fake);
        this.facade = new BackupFacade(config, port);
        this.stream = new TaskStream(port);
        this.confirmations = new Confirmations(2);
        this.idempotency = new Idempotency(60);

        ApiHandlers apiHandlers = new ApiHandlers(config, port, facade, auth, sessions, stream, confirmations,
            idempotency, this::serverInfo, BaruSikoZako_Web.version());
        WebHandler handler = new WebHandler(apiHandlers.router(), StaticAssets.load(), auth, config);
        this.runtime = HttpRuntime.create(config.server(), config.tls(), handler, directory);
        handler.bind(runtime);
        runtime.start();
        this.base = "https://127.0.0.1:" + portNumber;
        this.client = trustAllClient();
        // Mirrors BaruSikoZako Web's housekeeping so subscription closure is observed in tests too.
        this.maintenance = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BaruSikoZako Web test maintenance");
            thread.setDaemon(true);
            return thread;
        });
        maintenance.scheduleWithFixedDelay(() -> {
            sessions.sweep();
            confirmations.sweep();
            idempotency.sweep();
            stream.healthCheck();
        }, 5, 5, TimeUnit.SECONDS);
        if (createAdministrator) bootstrapAdministrator();
    }

    public Auth bootstrapAdministrator() throws Exception {
        String tokenField = enrollmentToken == null ? "" : "\"token\":\"" + enrollmentToken + "\",";
        Reply reply = post("/api/v1/bootstrap",
            "{" + tokenField + "\"username\":\"" + ADMIN + "\",\"password\":\"" + PASSWORD + "\"}",
            null, null);
        if (reply.status() != 200) {
            throw new IllegalStateException("bootstrap failed: " + reply.status() + " " + reply.body());
        }
        return new Auth(reply.cookie(), (String) reply.json().get("csrfToken"));
    }

    public Auth login(String username, String password) throws Exception {
        Reply reply = post("/api/v1/session",
            "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", null, null);
        if (reply.status() != 200) throw new IllegalStateException("login failed: " + reply.status());
        return new Auth(reply.cookie(), (String) reply.json().get("csrfToken"));
    }

    public Reply get(String path) throws Exception {
        return get(path, null);
    }

    public Reply get(String path, String cookie) throws Exception {
        return send("GET", path, null, cookie, null, null);
    }

    public Reply post(String path, String body, String cookie, String csrf) throws Exception {
        return send("POST", path, body, cookie, csrf, null);
    }

    public Reply post(String path, String body, String cookie, String csrf, Map<String, String> headers)
        throws Exception {
        return send("POST", path, body, cookie, csrf, headers);
    }

    public Reply delete(String path, String cookie, String csrf, String confirmToken) throws Exception {
        return send("DELETE", path, null, cookie, csrf, confirmToken == null ? null
            : Map.of("X-Confirm-Token", confirmToken));
    }

    public Reply send(String method, String path, String body, String cookie, String csrf,
                      Map<String, String> extra) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(20));
        if (cookie != null) builder.header("Cookie", AuthService.COOKIE + "=" + cookie);
        if (csrf != null) builder.header("X-CSRF-Token", csrf);
        if (extra != null) extra.forEach(builder::header);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body(), response.headers());
    }

    public static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    /** Throwaway PKCS12 shared by the whole test JVM. */
    public static synchronized Path keyStore() throws Exception {
        Path path = Path.of(System.getProperty("barusikozako_web.test.keystore",
            "build/test-tls/server.p12"));
        if (Files.isRegularFile(path)) return path;
        Files.createDirectories(path.toAbsolutePath().getParent());
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "barusikozako_web",
            "-keyalg", "RSA", "-keysize", "2048", "-validity", "3", "-storetype", "PKCS12",
            "-keystore", path.toString(), "-storepass", "changeit",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1")
            .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
        return path;
    }

    private Map<String, Object> serverInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("protocol", config.server().secure() ? "https" : "http");
        info.put("origin", config.server().origin());
        info.put("workerThreads", config.server().workerThreads());
        info.put("poolSize", runtime.poolSize());
        info.put("activeWorkers", runtime.activeWorkers());
        info.put("queuedRequests", runtime.queuedRequests());
        info.put("freeStreamSlots", runtime.freeStreamSlots());
        info.put("streamClients", stream.clientCount());
        info.put("sessions", sessions.size());
        info.put("uiVersion", BaruSikoZako_Web.version());
        Map<String, Object> security = new LinkedHashMap<>();
        security.put("algorithm", config.authentication().password().algorithm());
        security.put("iterations", config.authentication().password().iterations());
        security.put("saltBytes", config.authentication().password().saltBytes());
        security.put("hashBytes", config.authentication().password().hashBytes());
        security.put("tokenBytes", config.authentication().session().tokenBytes());
        security.put("idleTimeoutSeconds", config.authentication().session().idleTimeoutSeconds());
        security.put("maxLifetimeSeconds", config.authentication().session().maxLifetimeSeconds());
        security.put("maxSessions", config.authentication().session().maxSessions());
        security.put("maxAttempts", config.authentication().rateLimit().maxAttempts());
        security.put("windowSeconds", config.authentication().rateLimit().windowSeconds());
        info.put("security", security);
        info.put("configPath", config.file().toString());
        info.put("userStore", users.file().toString());
        return info;
    }

    public static HttpClient trustAllClient() throws Exception {
        return HttpClient.newBuilder()
            .sslContext(trustAllContext())
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    }

    public static SSLContext trustAllContext() throws Exception {
        TrustManager[] managers = {new X509ExtendedTrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType,
                                                     java.net.Socket socket) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType,
                                                     java.net.Socket socket) {}
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType,
                                                     javax.net.ssl.SSLEngine engine) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType,
                                                     javax.net.ssl.SSLEngine engine) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers, new SecureRandom());
        return context;
    }

    private static String yaml(int port, Path keyStore, Map<String, String> overrides) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("bind", "127.0.0.1");
        values.put("port", String.valueOf(port));
        values.put("protocol", "https");
        values.put("workerThreads", "4");
        values.put("queueCapacity", "16");
        values.put("streamClients", "4");
        values.put("keyStore", keyStore.toAbsolutePath().toString().replace("\\", "/"));
        values.put("iterations", String.valueOf(600_000));
        values.put("idleTimeoutSeconds", "1800");
        values.put("maxLifetimeSeconds", "86400");
        values.put("maxSessions", "8");
        values.put("maxAttempts", "5");
        values.put("windowSeconds", "60");
        // The shared fixtures exercise the token flow explicitly; loopback mode is covered
        // by its own tests.
        values.put("enrollment", "always");
        values.values().removeIf(java.util.Objects::isNull);
        values.putAll(overrides);
        return """
            schema: 1
            server:
              enabled: true
              bind: "%s"
              port: %s
              protocol: %s
              workerThreads: %s
              queueCapacity: %s
              maxBodyBytes: 4096
              streamClients: %s
              shutdownGraceSeconds: 0
              plaintextRiskAcknowledged: %s
            tls:
              keyStore: "%s"
              keyStoreType: PKCS12
              keyStorePassword: changeit
            authentication:
              password:
                algorithm: PBKDF2WithHmacSHA256
                saltBytes: 16
                hashBytes: 32
                iterations: %s
              session:
                tokenBytes: 32
                idleTimeoutSeconds: %s
                maxLifetimeSeconds: %s
                maxSessions: %s
              rateLimit:
                maxAttempts: %s
                windowSeconds: %s
              userStore: "config/barusikozako_web/users.json"
              enrollment: %s
              bootstrapTokenMinutes: 30
            integration:
              repositoryId: ""
              sourceId: world
              restoreTargetId: world
              queryTimeoutSeconds: 10
            """.formatted(values.get("bind"), values.get("port"), values.get("protocol"),
            values.get("workerThreads"), values.get("queueCapacity"), values.get("streamClients"),
            values.getOrDefault("plaintextRiskAcknowledged", "false"), values.get("keyStore"),
            values.get("iterations"), values.get("idleTimeoutSeconds"), values.get("maxLifetimeSeconds"),
            values.get("maxSessions"), values.get("maxAttempts"), values.get("windowSeconds"),
            values.get("enrollment"));
    }

    @Override
    public void close() {
        maintenance.shutdownNow();
        try {
            runtime.close(0);
        } catch (RuntimeException ignored) {
            // Best effort during teardown.
        }
        stream.close();
        port.close();
        sessions.clear();
    }

    public List<String> cookieNames() {
        return List.of(AuthService.COOKIE);
    }

    public Optional<String> enrollmentToken() {
        return Optional.ofNullable(enrollmentToken);
    }
}
