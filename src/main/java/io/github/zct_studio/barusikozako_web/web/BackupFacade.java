// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.web;

import io.github.zct_studio.barusikozako_web.config.Config;
import io.github.zct_studio.barusikozako_web.http.ApiError;
import io.github.zct_studio.barusikozako_web.port.BackupPort;
import io.github.zct_studio.barusikozako_web.port.PortException;
import io.github.zct_studio.barusikozako_web.util.Log;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class BackupFacade {
    private static final long REPOSITORY_TTL_MILLIS = 60_000;
    private static final long CAPABILITY_TTL_MILLIS = 15_000;

    private final Config config;
    private final BackupPort port;
    private final Object repositoryLock = new Object();

    private volatile String repositoryId;
    private volatile long repositoryExpiry;
    private volatile Map<String, BackupPort.Availability> capabilities = Map.of();
    private volatile long capabilitiesExpiry;
    private volatile boolean capabilitiesLoading;

    public BackupFacade(Config config, BackupPort port) {
        this.config = config;
        this.port = port;
    }

    public void prewarm() {
        Thread thread = new Thread(() -> {
            try {
                repository();
                refreshCapabilities();
            } catch (RuntimeException | PortException e) {
                Log.debug(() -> "Backup facade warm-up skipped: " + e.getMessage());
            }
        }, "BaruSikoZako Web warm-up");
        thread.setDaemon(true);
        thread.start();
    }

    public String repository() throws PortException {
        String configured = config.integration().repositoryId();
        if (configured != null && !configured.isBlank()) return configured;
        String cached = repositoryId;
        if (cached != null && System.currentTimeMillis() < repositoryExpiry) return cached;
        synchronized (repositoryLock) {
            if (repositoryId != null && System.currentTimeMillis() < repositoryExpiry) return repositoryId;
            List<BackupPort.Repository> repositories = await(port.repositories(), "repository lookup");
            if (repositories.isEmpty()) throw PortException.unavailable("the host reports no repository");
            String id = repositories.get(0).id();
            repositoryId = id;
            repositoryExpiry = System.currentTimeMillis() + REPOSITORY_TTL_MILLIS;
            return id;
        }
    }

    public Map<String, BackupPort.Availability> capabilities() {
        if (System.currentTimeMillis() > capabilitiesExpiry) refreshCapabilities();
        return capabilities;
    }

    private void refreshCapabilities() {
        if (capabilitiesLoading) return;
        capabilitiesLoading = true;
        try {
            port.capabilities().whenComplete((states, failure) -> {
                capabilitiesLoading = false;
                if (failure != null) {
                    Log.debug(() -> "Capability query failed: " + failure.getClass().getSimpleName());
                    return;
                }
                capabilities = Map.copyOf(states);
                capabilitiesExpiry = System.currentTimeMillis() + CAPABILITY_TTL_MILLIS;
            });
        } catch (RuntimeException e) {
            capabilitiesLoading = false;
        }
    }

    public <T> T await(java.util.concurrent.CompletionStage<T> stage, String what) throws PortException {
        try {
            return stage.toCompletableFuture().get(config.integration().queryTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw PortException.timeout(what + " timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw PortException.internal(what + " was interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof PortException portFailure) throw portFailure;
            throw PortException.internal(what + " failed: " + (cause == null ? "unknown" : cause.getMessage()), cause);
        }
    }

    public void requireCapability(String kind) throws ApiError {
        BackupPort.Availability availability = capabilities().get(kind);
        if (availability == null || availability == BackupPort.Availability.AVAILABLE) return;
        if (availability == BackupPort.Availability.UNSUPPORTED) {
            throw new ApiError(501, "capability_unsupported",
                "The host reports this operation as unsupported");
        }
        throw new ApiError(503, "capability_unavailable", "The host reports this operation as temporarily unavailable");
    }

    public BackupPort.SubmitOutcome submit(BackupPort.Command command, String actor)
        throws PortException, ApiError {
        BackupPort.SubmitOutcome outcome = port.submit(command, actor);
        if (outcome.accepted()) return outcome;
        String rejection = outcome.rejection() == null ? "UNKNOWN" : outcome.rejection();
        throw switch (rejection) {
            case "BUSY" -> new ApiError(409, "task_conflict",
                "Another task already owns this repository; wait for it to finish");
            case "UNAVAILABLE" -> ApiError.unavailable("backend_unavailable");
            case "NOT_AUTHORIZED" -> new ApiError(403, "integration_not_authorized",
                "This integration lacks the required grant; add barusikozako_web to api.integrations "
                    + "(and api.maintenanceIntegrations for delete and restore)");
            case "UNSUPPORTED" -> ApiError.unsupported("capability_unsupported");
            case "INVALID_REQUEST" -> new ApiError(400, "invalid_request", "The host rejected the request");
            default -> new ApiError(500, "backend_rejected", "Unexpected host rejection: " + rejection);
        };
    }

    public CompletionStage<Boolean> snapshotExists(String repositoryId, String snapshotId) {
        return port.snapshot(repositoryId, snapshotId)
            .handle((found, failure) -> failure == null && found.isPresent());
    }
}
