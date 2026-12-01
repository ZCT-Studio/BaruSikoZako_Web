// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.bridge.BackupServicePort;
import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.config.ConfigLoader;
import io.github.zct_studio.barusikozako_web.config.ConfigTemplate;
import io.github.zct_studio.barusikozako_web.http.HttpRuntime;
import io.github.zct_studio.barusikozako_web.http.StaticAssets;
import io.github.zct_studio.barusikozako_web.security.PasswordHasher;
import io.github.zct_studio.barusikozako_web.security.RateLimiter;
import io.github.zct_studio.barusikozako_web.security.SessionStore;
import io.github.zct_studio.barusikozako_web.security.UserStore;
import io.github.zct_studio.barusikozako_web.util.Log;
import io.github.zct_studio.barusikozako_web.web.ApiHandlers;
import io.github.zct_studio.barusikozako_web.web.AuthService;
import io.github.zct_studio.barusikozako_web.web.BackupFacade;
import io.github.zct_studio.barusikozako_web.web.Confirmations;
import io.github.zct_studio.barusikozako_web.web.Idempotency;
import io.github.zct_studio.barusikozako_web.web.TaskStream;
import io.github.zct_studio.barusikozako_web.web.WebHandler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class BaruSikoZako_Web {
    private static final BaruSikoZako_Web INSTANCE = new BaruSikoZako_Web();
    private static final String DEFAULT_CONFIG = "config/barusikozako_web/barusikozako_web.yml";

    private final Object lifecycle = new Object();
    private boolean running;
    private boolean shutdownHookInstalled;

    private Config config;
    private UserStore userStore;
    private SessionStore sessions;
    private AuthService auth;
    private BackupServicePort port;
    private TaskStream stream;
    private Confirmations confirmations;
    private Idempotency idempotency;
    private ScheduledExecutorService maintenance;
    private HttpRuntime http;

    private BaruSikoZako_Web() {}

    /** Called by the loader integration; the installer attaches the host service to the port. */
    public static void attach(java.util.function.Consumer<BackupServicePort> installer) {
        INSTANCE.install(installer);
    }

    /** Called by the loader integration when the host delivers the 1.3.0 GameContext view. */
    public static void attachGameContext(java.util.function.Consumer<BackupServicePort> installer) {
        INSTANCE.installGameContext(installer);
    }

    private void installGameContext(java.util.function.Consumer<BackupServicePort> installer) {
        synchronized (lifecycle) {
            if (running && port != null) {
                installer.accept(port);
            }
        }
    }

    private void install(java.util.function.Consumer<BackupServicePort> installer) {
        synchronized (lifecycle) {
            if (running) {
                installer.accept(port);
                facadeRefresh();
                return;
            }
            try {
                start(installer);
            } catch (Throwable failure) {
                Log.error("BaruSikoZako Web did not start: " + failure.getMessage(), failure);
                stop();
            }
        }
    }

    private void facadeRefresh() {
        if (stream != null) stream.healthCheck();
    }

    private void start(java.util.function.Consumer<BackupServicePort> installer) throws Exception {
        Path base = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        String configuredPath = System.getProperty("barusikozako_web.config", DEFAULT_CONFIG);
        Path configPath = Path.of(configuredPath);
        if (!configPath.isAbsolute()) configPath = base.resolve(configPath).normalize();
        ConfigTemplate.createIfMissing(configPath);
        config = ConfigLoader.load(configPath);
        if (!config.server().enabled()) {
            Log.info("Web interface disabled by configuration; nothing to start");
            return;
        }

        userStore = UserStore.open(resolve(base, config.authentication().userStore()));
        sessions = new SessionStore(config.authentication().session());
        RateLimiter limiter = new RateLimiter(config.authentication().rateLimit().maxAttempts(),
            config.authentication().rateLimit().windowSeconds());
        PasswordHasher hasher = new PasswordHasher(config.authentication().password().algorithm());
        auth = new AuthService(config, userStore, sessions, limiter, hasher);

        auth.prepareEnrollment().ifPresentOrElse(issued -> Log.warn("""
            BaruSikoZako Web has no account yet. Open %s and paste this one-time enrollment token:
              %s
            It expires at %s and is never written to disk. / 首次使用请在页面填入此一次性令牌，令牌不会写入磁盘。"""
            .formatted(config.server().origin(), issued.token(), issued.enrollment().expiresAt())),
            () -> {
                if (auth.enrollmentTokenRequired()) return;
                if (auth.bootstrapRequired()) Log.info("""
                    BaruSikoZako Web has no account yet. Open %s to create the administrator account;                     no enrollment token is required. / 首次使用直接打开 %s 设置管理员账户，无需令牌。"""
                    .formatted(config.server().origin(), config.server().origin()));
            });

        port = new BackupServicePort(config.integration().queryTimeoutSeconds(), config.audit(),
            base.resolve("logs").resolve("barusikozako"));
        installer.accept(port);
        BackupFacade facade = new BackupFacade(config, port);
        stream = new TaskStream(port);
        confirmations = new Confirmations(120);
        idempotency = new Idempotency(600);

        StaticAssets assets = StaticAssets.load();
        ApiHandlers api = new ApiHandlers(config, port, facade, auth, sessions, stream, confirmations, idempotency,
            this::serverInfo, version());
        WebHandler handler = new WebHandler(api.router(), assets, auth, config);
        http = HttpRuntime.create(config.server(), config.tls(), handler, base);
        handler.bind(http);
        http.start();

        maintenance = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BaruSikoZako Web maintenance");
            thread.setDaemon(true);
            return thread;
        });
        // Five seconds is enough to notice a host-side subscription closure without
        // measurable idle cost: the tick only touches bounded in-memory maps.
        maintenance.scheduleWithFixedDelay(this::housekeeping, 5, 5, TimeUnit.SECONDS);
        installShutdownHook();
        running = true;
        facade.prewarm();
        Log.info("BaruSikoZako Web ready: {0} (config {1})", config.server().origin(), config.file());
    }

    private static Path resolve(Path base, String path) {
        Path resolved = Path.of(path);
        return resolved.isAbsolute() ? resolved : base.resolve(resolved).normalize();
    }

    private void housekeeping() {
        try {
            if (sessions != null) sessions.sweep();
            if (confirmations != null) confirmations.sweep();
            if (idempotency != null) idempotency.sweep();
            if (stream != null) stream.healthCheck();
        } catch (RuntimeException failure) {
            Log.warn("Housekeeping failed: {0}", failure.getClass().getSimpleName());
        }
    }

    private Map<String, Object> serverInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        HttpRuntime current = http;
        if (current == null) return info;
        info.put("protocol", current.secure() ? "https" : "http");
        info.put("origin", current.origin());
        info.put("workerThreads", current.workerThreads());
        info.put("poolSize", current.poolSize());
        info.put("activeWorkers", current.activeWorkers());
        info.put("queuedRequests", current.queuedRequests());
        info.put("freeStreamSlots", current.freeStreamSlots());
        info.put("streamClients", stream == null ? 0 : stream.clientCount());
        info.put("sessions", sessions == null ? 0 : sessions.size());
        info.put("uiVersion", version());
        Config active = config;
        if (active != null) {
            Map<String, Object> security = new LinkedHashMap<>();
            security.put("algorithm", active.authentication().password().algorithm());
            security.put("iterations", active.authentication().password().iterations());
            security.put("saltBytes", active.authentication().password().saltBytes());
            security.put("hashBytes", active.authentication().password().hashBytes());
            security.put("tokenBytes", active.authentication().session().tokenBytes());
            security.put("idleTimeoutSeconds", active.authentication().session().idleTimeoutSeconds());
            security.put("maxLifetimeSeconds", active.authentication().session().maxLifetimeSeconds());
            security.put("maxSessions", active.authentication().session().maxSessions());
            security.put("maxAttempts", active.authentication().rateLimit().maxAttempts());
            security.put("windowSeconds", active.authentication().rateLimit().windowSeconds());
            info.put("security", security);
            info.put("configPath", active.file().toString());
        }
        if (userStore != null) info.put("userStore", userStore.file().toString());
        return info;
    }

    /**
     * The released version is authoritative from the build (manifest + generated
     * resource). Running from a bare classpath has no manifest, so the generated
     * resource keeps the in-app version at the released 1.0.0 instead of "dev".
     */
    public static String version() {
        String manifest = BaruSikoZako_Web.class.getPackage().getImplementationVersion();
        if (manifest != null && !manifest.isBlank()) return manifest.strip();
        try (InputStream in = BaruSikoZako_Web.class.getResourceAsStream("/barusikozako_web-version.properties")) {
            if (in != null) {
                Properties properties = new Properties();
                properties.load(in);
                String value = properties.getProperty("version");
                if (value != null && !value.isBlank()) return value.strip();
            }
        } catch (IOException ignored) {
            // Fall through to the built-in release version.
        }
        return "1.0.0";
    }

    private void installShutdownHook() {
        if (shutdownHookInstalled) return;
        shutdownHookInstalled = true;
        Thread hook = new Thread(this::stop, "BaruSikoZako Web shutdown");
        hook.setDaemon(false);
        try {
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException alreadyStopping) {
            Log.debug(() -> "JVM is already shutting down; hook not installed");
        }
    }

    /** Releases the listener, pools, streams and sessions. Safe to call twice. */
    public void stop() {
        synchronized (lifecycle) {
            running = false;
            if (http != null) {
                http.close(config == null ? 3 : config.server().shutdownGraceSeconds());
                http = null;
            }
            if (stream != null) {
                stream.close();
                stream = null;
            }
            if (port != null) {
                port.close();
                port = null;
            }
            if (maintenance != null) {
                maintenance.shutdownNow();
                maintenance = null;
            }
            if (sessions != null) {
                sessions.clear();
                sessions = null;
            }
            auth = null;
            userStore = null;
            confirmations = null;
            idempotency = null;
            config = null;
        }
    }

    /** Exposed for diagnostics and tests; not part of the mod-facing surface. */
    public static BaruSikoZako_Web instance() {
        return INSTANCE;
    }

    public boolean running() {
        synchronized (lifecycle) {
            return running;
        }
    }
}
