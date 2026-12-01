// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.http;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

public final class HttpRuntime implements AutoCloseable {
    public static final class StartupException extends Exception {
        public StartupException(String message) { super(message); }
        public StartupException(String message, Throwable cause) { super(message, cause); }
    }

    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final Semaphore requestAdmission;
    private final Semaphore streamAdmission;
    private final boolean secure;
    private final String origin;
    private final int requestThreads;
    private volatile boolean running;

    private HttpRuntime(HttpServer server, ThreadPoolExecutor workers, Semaphore requestAdmission,
                        Semaphore streamAdmission, boolean secure, String origin, int requestThreads) {
        this.server = server;
        this.workers = workers;
        this.requestAdmission = requestAdmission;
        this.streamAdmission = streamAdmission;
        this.secure = secure;
        this.origin = origin;
        this.requestThreads = requestThreads;
    }

    public static HttpRuntime create(Config.Server serverConfig, Config.Tls tls, HttpHandler handler, Path baseDirectory)
        throws StartupException {
        SSLContext context = null;
        if (serverConfig.secure()) {
            context = loadTls(tls, baseDirectory);
        }
        InetSocketAddress address;
        try {
            address = new InetSocketAddress(InetAddress.getByName(serverConfig.hostLiteral()), serverConfig.port());
        } catch (IOException e) {
            throw new StartupException("cannot resolve bind address " + serverConfig.bind(), e);
        }

        HttpServer server;
        try {
            if (context == null) {
                server = HttpServer.create(address, 64);
            } else {
                HttpsServer https = HttpsServer.create(address, 64);
                SSLParameters parameters = context.getDefaultSSLParameters();
                parameters.setProtocols(supportedProtocols(parameters.getProtocols()));
                parameters.setNeedClientAuth(false);
                https.setHttpsConfigurator(new HttpsConfigurator(context) {
                    @Override public void configure(HttpsParameters incoming) {
                        incoming.setSSLParameters(parameters);
                    }
                });
                server = https;
            }
        } catch (BindException e) {
            throw new StartupException("port " + serverConfig.port() + " on " + serverConfig.bind()
                + " is already in use / 端口已被占用", e);
        } catch (IOException e) {
            throw new StartupException("cannot bind " + serverConfig.origin() + ": " + e.getMessage(), e);
        }

        ThreadPoolExecutor workers = getThreadPoolExecutor(serverConfig);
        server.setExecutor(workers);
        server.createContext("/", handler);
        Semaphore requestAdmission = new Semaphore(serverConfig.workerThreads() + serverConfig.queueCapacity());
        Semaphore streamAdmission = new Semaphore(serverConfig.streamClients());
        return new HttpRuntime(server, workers, requestAdmission, streamAdmission, serverConfig.secure(),
            serverConfig.origin(), serverConfig.workerThreads());
    }

    private static ThreadPoolExecutor getThreadPoolExecutor(Config.Server serverConfig) {
        int poolSize = serverConfig.workerThreads() + serverConfig.streamClients();
        ThreadPoolExecutor workers = new ThreadPoolExecutor(poolSize, poolSize, 60, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(serverConfig.queueCapacity()), runnable -> {
                Thread thread = new Thread(runnable, "BaruSikoZako Web http");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
        workers.allowCoreThreadTimeOut(true);
        return workers;
    }

    private static String[] supportedProtocols(String[] available) {
        var supported = Arrays.stream(available)
            .filter(protocol -> protocol.equals("TLSv1.3") || protocol.equals("TLSv1.2"))
            .toArray(String[]::new);
        return supported.length == 0 ? available : supported;
    }

    private static SSLContext loadTls(Config.Tls tls, Path baseDirectory) throws StartupException {
        Path keyStorePath = Path.of(tls.keyStore());
        if (!keyStorePath.isAbsolute()) keyStorePath = baseDirectory.resolve(keyStorePath).normalize();
        if (!Files.isRegularFile(keyStorePath)) {
            throw new StartupException("keystore not found: " + keyStorePath
                + " / 找不到密钥库；可用 keytool -genkeypair -alias barusikozako_web -keyalg RSA -keysize 2048 "
                + "-validity 825 -storetype PKCS12 -keystore config/barusikozako_web/server.p12 "
                + "-dname CN=localhost 生成");
        }
        char[] password = resolvePassword(tls);
        try (InputStream in = Files.newInputStream(keyStorePath)) {
            KeyStore keyStore = KeyStore.getInstance(tls.keyStoreType());
            keyStore.load(in, password);
            if (!hasPrivateKey(keyStore)) {
                throw new StartupException("keystore " + keyStorePath + " contains no private key / 密钥库中没有私钥");
            }
            KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(keyStore, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(factory.getKeyManagers(), null, null);
            return context;
        } catch (StartupException e) {
            throw e;
        } catch (java.security.UnrecoverableKeyException e) {
            throw new StartupException("keystore password is incorrect / 密钥库口令错误", e);
        } catch (Exception e) {
            throw new StartupException("cannot initialise TLS from " + keyStorePath + ": " + e.getMessage(), e);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static char[] resolvePassword(Config.Tls tls) {
        if (tls.keyStorePassword() != null && !tls.keyStorePassword().isEmpty()) {
            return tls.keyStorePassword().toCharArray();
        }
        String environment = System.getenv("BARUSIKOZAKO_WEB_KEYSTORE_PASSWORD");
        return environment == null ? new char[0] : environment.toCharArray();
    }

    private static boolean hasPrivateKey(KeyStore keyStore) throws Exception {
        Enumeration<String> aliases = keyStore.aliases();
        while (aliases.hasMoreElements()) {
            if (keyStore.isKeyEntry(aliases.nextElement())) return true;
        }
        return false;
    }

    public void start() {
        server.start();
        running = true;
        Log.info("Web interface listening on {0}", origin);
    }

    public boolean admission(boolean stream) {
        return (stream ? streamAdmission : requestAdmission).tryAcquire();
    }

    public void release(boolean stream) {
        (stream ? streamAdmission : requestAdmission).release();
    }

    public int freeStreamSlots() {
        return streamAdmission.availablePermits();
    }

    public boolean secure() { return secure; }

    public String origin() { return origin; }

    public boolean running() { return running; }

    public int activeWorkers() { return workers.getActiveCount(); }

    public int queuedRequests() { return workers.getQueue().size(); }

    public int workerThreads() { return requestThreads; }

    public int poolSize() { return workers.getMaximumPoolSize(); }

    @Override
    public void close() {
        close(1);
    }

    public void close(int graceSeconds) {
        if (!running && server == null) return;
        running = false;
        try {
            server.stop(Math.max(0, graceSeconds));
        } catch (RuntimeException e) {
            Log.warn("HTTP server stop raised {0}", e.getClass().getName());
        }
        workers.shutdown();
        try {
            if (!workers.awaitTermination(2, TimeUnit.SECONDS)) workers.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            workers.shutdownNow();
        }
        Log.info("Web interface stopped");
    }
}
