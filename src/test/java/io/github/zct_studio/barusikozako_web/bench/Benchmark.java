// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.bench;

import io.github.zct_studio.barusikozako_web.testsupport.FakeBackupService;
import io.github.zct_studio.barusikozako_web.testsupport.TestEnvironment;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Measures latency, idle CPU, memory and thread footprint against the real HTTPS stack
 * with a fake backend. Results are written as Markdown so the test report cannot drift
 * from the numbers that were actually observed.
 */
public final class Benchmark {
    private static final int SEQUENTIAL = 300;
    private static final int CONCURRENT_THREADS = 8;
    private static final int CONCURRENT_PER_THREAD = 40;
    private static final int IDLE_SECONDS = 30;
    private static final int SETTLE_SECONDS = 5;

    private Benchmark() {}

    public static void main(String[] args) throws Exception {
        Path outputDirectory = Path.of(args.length > 0 ? args[0] : "build/bench");
        Files.createDirectories(outputDirectory);

        FakeBackupService fake = new FakeBackupService();
        try (TestEnvironment env = TestEnvironment.start(fake)) {
            TestEnvironment.Auth auth = env.login(TestEnvironment.ADMIN, TestEnvironment.PASSWORD);

            for (int i = 0; i < 20; i++) env.get("/api/v1/snapshots?limit=20", auth.cookie());

            List<Long> sequential = new ArrayList<>();
            long bytes = 0;
            for (int i = 0; i < SEQUENTIAL; i++) {
                long start = System.nanoTime();
                TestEnvironment.Reply reply = env.get("/api/v1/snapshots?limit=20", auth.cookie());
                sequential.add(System.nanoTime() - start);
                if (reply.status() != 200) throw new IllegalStateException("status " + reply.status());
                bytes += reply.body().getBytes(StandardCharsets.UTF_8).length;
            }

            List<Long> concurrent = new ArrayList<>();
            ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_THREADS);
            CountDownLatch start = new CountDownLatch(1);
            List<java.util.concurrent.Future<List<Long>>> futures = new ArrayList<>();
            for (int t = 0; t < CONCURRENT_THREADS; t++) {
                futures.add(pool.submit(() -> {
                    List<Long> samples = new ArrayList<>();
                    start.await(5, TimeUnit.SECONDS);
                    for (int i = 0; i < CONCURRENT_PER_THREAD; i++) {
                        long begin = System.nanoTime();
                        env.get("/api/v1/snapshots?limit=20", auth.cookie());
                        samples.add(System.nanoTime() - begin);
                    }
                    return samples;
                }));
            }
            long concurrentStart = System.nanoTime();
            start.countDown();
            for (var future : futures) concurrent.addAll(future.get(120, TimeUnit.SECONDS));
            long concurrentWall = System.nanoTime() - concurrentStart;
            pool.shutdownNow();

            com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            // Let JIT and GC settle so the idle window measures the service, not warm-up.
            Thread.sleep(SETTLE_SECONDS * 1000L);
            ThreadMXBean threads = ManagementFactory.getThreadMXBean();
            long appCpuBefore = appThreadCpu(threads);
            long cpuBefore = os.getProcessCpuTime();
            long idleStart = System.nanoTime();
            Thread.sleep(IDLE_SECONDS * 1000L);
            long cpuAfter = os.getProcessCpuTime();
            long appCpuAfter = appThreadCpu(threads);
            long idleNanos = System.nanoTime() - idleStart;
            double idlePercent = (cpuAfter - cpuBefore) * 100.0 / idleNanos;
            double appIdlePercent = (appCpuAfter - appCpuBefore) * 100.0 / idleNanos;

            System.gc();
            Thread.sleep(400);
            System.gc();
            Thread.sleep(200);
            Runtime runtime = Runtime.getRuntime();
            long usedHeap = runtime.totalMemory() - runtime.freeMemory();

            int liveThreads = threads.getThreadCount();
            int peakThreads = threads.getPeakThreadCount();
            long appThreads = Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("BaruSikoZako Web")).count();

            String markdown = """
                # BaruSikoZako Web resource and latency measurements

                Generated by `./gradlew bench` on %s.
                Environment: Java %s, %s %s, %d logical CPUs.
                Backend: in-process fake implementing the real BaruSikoZako API (no Minecraft world I/O).
                Transport: HTTPS (TLS 1.3/1.2) on loopback, workerThreads=4, queueCapacity=16, streamClients=4.

                | Measurement | Value |
                | --- | --- |
                | Sequential requests | %d |
                | p50 latency | %.2f ms |
                | p95 latency | %.2f ms |
                | p99 latency | %.2f ms |
                | Mean latency | %.2f ms |
                | Throughput (sequential) | %.0f req/s |
                | Concurrent requests | %d over %d threads |
                | Concurrent p50 / p95 | %.2f ms / %.2f ms |
                | Concurrent throughput | %.0f req/s |
                | Average response size | %.1f KiB |
                | Idle CPU, whole JVM (no clients) | %.3f %% of one core (%.3f %% of the machine) |
                | Idle CPU, BaruSikoZako Web threads only | %.4f %% of one core |
                | Heap after GC (test JVM) | %.1f MiB |
                | Live threads (test JVM) | %d (peak %d) |
                | Live BaruSikoZako Web threads | %d |

                Notes:
                - Idle CPU was sampled for %d s with no browser attached; the service performs no backup polling in that state.
                - Heap and thread numbers include the test harness, the fake backend and the JDK HTTP client.
                - Latency is end-to-end over TLS on loopback, including JSON rendering.
                """.formatted(
                java.time.LocalDateTime.now().withNano(0),
                System.getProperty("java.version"),
                System.getProperty("os.name"), System.getProperty("os.version"),
                runtime.availableProcessors(),
                sequential.size(),
                percentile(sequential, 50) / 1_000_000.0,
                percentile(sequential, 95) / 1_000_000.0,
                percentile(sequential, 99) / 1_000_000.0,
                mean(sequential) / 1_000_000.0,
                1_000_000_000.0 / mean(sequential),
                concurrent.size(), CONCURRENT_THREADS,
                percentile(concurrent, 50) / 1_000_000.0,
                percentile(concurrent, 95) / 1_000_000.0,
                concurrent.size() / (concurrentWall / 1_000_000_000.0),
                bytes / (double) sequential.size() / 1024.0,
                idlePercent,
                idlePercent / runtime.availableProcessors(),
                appIdlePercent,
                usedHeap / (1024.0 * 1024.0),
                liveThreads, peakThreads,
                appThreads,
                IDLE_SECONDS);

            Path file = outputDirectory.resolve("benchmark.md");
            Files.writeString(file, markdown, StandardCharsets.UTF_8);
            System.out.println(markdown);
            System.out.println("\nWritten to " + file.toAbsolutePath());
        }
    }

    private static long appThreadCpu(ThreadMXBean threads) {
        long total = 0;
        for (long id : threads.getAllThreadIds()) {
            java.lang.management.ThreadInfo info = threads.getThreadInfo(id);
            if (info != null && info.getThreadName().startsWith("BaruSikoZako Web")
                && threads.getThreadCpuTime(id) > 0) {
                total += threads.getThreadCpuTime(id);
            }
        }
        return total;
    }

    private static double mean(List<Long> samples) {
        return samples.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private static double percentile(List<Long> samples, int percentile) {
        long[] sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        if (sorted.length == 0) return 0;
        int index = (int) Math.ceil(percentile / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    static {
        // Keep the JVM from printing locale-dependent decimals into the report.
        Locale.setDefault(Locale.ROOT);
    }
}
