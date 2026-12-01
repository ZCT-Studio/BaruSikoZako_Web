// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web;

import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;
import io.github.zct_studio.barusikozako_web.web.AuthService;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSocket;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Uses a raw TLS socket rather than an HTTP client so chunked framing and long-lived
 * streams are observed exactly as a browser's EventSource would see them.
 */
class StreamTest extends ApiTestBase {

    private static final class Sse implements AutoCloseable {
        private final Socket socket;
        private final BlockingQueue<String> lines;
        private final Thread reader;
        private final int status;

        private Sse(Socket socket, int status, Thread reader, BlockingQueue<String> lines) {
            this.socket = socket;
            this.status = status;
            this.reader = reader;
            this.lines = lines;
        }

        static Sse open(int port, String cookie) throws Exception {
            SSLSocket socket = (SSLSocket) TestEnvironment.trustAllContext()
                .getSocketFactory().createSocket("127.0.0.1", port);
            socket.startHandshake();
            BufferedWriter out = new BufferedWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            out.write("GET /api/v1/events HTTP/1.1\r\n");
            out.write("Host: 127.0.0.1:" + port + "\r\n");
            if (cookie != null) out.write("Cookie: " + AuthService.COOKIE + "=" + cookie + "\r\n");
            out.write("Accept: text/event-stream\r\nConnection: keep-alive\r\n\r\n");
            out.flush();

            BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = in.readLine();
            int status = statusLine == null ? 0 : Integer.parseInt(statusLine.split(" ")[1]);
            String header;
            while ((header = in.readLine()) != null && !header.isEmpty()) {
                // Drain the response headers.
            }
            BlockingQueue<String> lines = new LinkedBlockingQueue<>();
            Thread reader = new Thread(() -> {
                try {
                    String line;
                    while ((line = in.readLine()) != null) lines.put(line);
                } catch (Exception ignored) {
                    // Socket closed.
                }
            }, "sse-reader");
            reader.setDaemon(true);
            reader.start();
            return new Sse(socket, status, reader, lines);
        }

        int status() { return status; }

        /** Scans buffered and new lines; unmatched lines stay buffered for later lookups. */
        String await(String prefix, long seconds) throws InterruptedException {
            return awaitMatch(line -> line.startsWith(prefix), seconds);
        }

        String awaitContains(String fragment, long seconds) throws InterruptedException {
            return awaitMatch(line -> line.contains(fragment), seconds);
        }

        private final java.util.List<String> buffered = new java.util.ArrayList<>();

        private String awaitMatch(java.util.function.Predicate<String> test, long seconds)
            throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (true) {
                for (java.util.Iterator<String> iterator = buffered.iterator(); iterator.hasNext(); ) {
                    String candidate = iterator.next();
                    if (test.test(candidate)) {
                        iterator.remove();
                        return candidate;
                    }
                }
                if (System.nanoTime() >= deadline) return null;
                String line = lines.poll(100, TimeUnit.MILLISECONDS);
                if (line != null) buffered.add(line);
            }
        }

        @Override public void close() {
            try {
                socket.close();
            } catch (Exception ignored) {
                // Already closed.
            }
            reader.interrupt();
        }
    }

    @Test
    void streamRequiresAuthentication() throws Exception {
        try (Sse sse = Sse.open(env.portNumber, null)) {
            assertEquals(401, sse.status());
        }
    }

    @Test
    void subscriptionExistsOnlyWhileAClientIsAttached() throws Exception {
        assertEquals(0, fake.activeSubscriptions(), "no subscription before a client connects");
        Sse sse = Sse.open(env.portNumber, admin.cookie());
        try {
            assertEquals(200, sse.status());
            assertNotNull(sse.await("event: hello", 6), "expected the hello frame");
            assertNotNull(sse.await("event: snapshot", 6), "expected the baseline snapshot frame");
            assertTrue(waitFor(() -> fake.activeSubscriptions() == 1, 5_000),
                "the host subscription appears once a client is attached");
        } finally {
            sse.close();
        }
        assertTrue(waitFor(() -> fake.activeSubscriptions() == 0, 9_000),
            "the host subscription must be released when the last client leaves");
    }

    @Test
    void taskProgressIsDeliveredToTheClient() throws Exception {
        try (Sse sse = Sse.open(env.portNumber, admin.cookie())) {
            assertEquals(200, sse.status());
            assertNotNull(sse.await("event: snapshot", 6));
            fake.progress("fake:7", 512, 1024L);
            assertNotNull(sse.await("event: task", 6), "expected a task frame");
            assertNotNull(sse.awaitContains("\"processedBytes\":512", 6), "expected the progress payload");
        }
    }

    @Test
    void hostClosureIsReportedToTheClient() throws Exception {
        try (Sse sse = Sse.open(env.portNumber, admin.cookie())) {
            assertEquals(200, sse.status());
            assertNotNull(sse.await("event: snapshot", 6));
            fake.closeSubscription("OVERFLOW");
            assertNotNull(sse.await("event: stream", 12), "expected a closed-stream frame");
            assertNotNull(sse.awaitContains("\"reason\":\"OVERFLOW\"", 12),
                "the frame must carry the host's close reason");
        }
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition, long millis)
        throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }
}
