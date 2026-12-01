// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.bridge;

import io.github.zct_studio.barusikozako.api.BackupRequest;
import io.github.zct_studio.barusikozako.api.BackupService;
import io.github.zct_studio.barusikozako.api.SnapshotRef;
import io.github.zct_studio.barusikozako.api.TaskId;
import io.github.zct_studio.barusikozako.api.TaskResult;
import io.github.zct_studio.barusikozako.api.TaskState;
import io.github.zct_studio.barusikozako_web.port.BackupPort;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

final class ApiMapping {
    private ApiMapping() {}

    static BackupPort.Repository repository(BackupService.RepositoryInfo info) {
        return new BackupPort.Repository(info.id(), info.displayName());
    }

    static BackupPort.Snapshot snapshot(BackupService.SnapshotInfo info, String folderName) {
        BackupRequest.Trigger trigger = info.trigger().orElse(null);
        return new BackupPort.Snapshot(
            info.snapshot().repositoryId(),
            info.snapshot().snapshotId(),
            info.createdAt(),
            info.sourceId(),
            info.consistency().name(),
            trigger == null ? null : trigger.source(),
            trigger == null ? null : trigger.reason(),
            trigger == null ? Map.of() : Map.copyOf(trigger.metadata()),
            optionalLong(info.archiveBytes()),
            optionalLong(info.logicalBytes()),
            info.elapsed().map(Duration::toMillis).orElse(null),
            info.layout().map(Enum::name).orElse(null),
            info.operator().map(BackupService.BackupOperator::name).orElse(null),
            info.operator().flatMap(BackupService.BackupOperator::id).map(java.util.UUID::toString).orElse(null),
            folderName);
    }

    static BackupPort.TaskInfo task(TaskState state) {
        return task(state, null);
    }

    static BackupPort.TaskInfo task(TaskState state, java.time.Instant submittedAt) {
        return new BackupPort.TaskInfo(
            state.id().value(),
            state.operation().name(),
            state.repositoryId(),
            state.phase().name(),
            state.processedBytes(),
            state.totalBytes().isPresent() ? state.totalBytes().getAsLong() : null,
            state.elapsed().toMillis(),
            state.operator().map(BackupService.BackupOperator::name).orElse(null),
            submittedAt,
            state.result().map(ApiMapping::result));
    }

    static BackupPort.TaskResultView result(TaskResult result) {
        if (result instanceof TaskResult.BackupCommitted committed) {
            return new BackupPort.TaskResultView("backup_committed", committed.snapshot().snapshotId(), null,
                optionalLong(committed.logicalBytes()), optionalLong(committed.archiveBytes()),
                committed.elapsed().map(Duration::toMillis).orElse(null), committed.relaxedFiles(), null, null, null,
                null);
        }
        if (result instanceof TaskResult.VerificationComplete verify) {
            return new BackupPort.TaskResultView("verification_complete", null, null, null, null, null, null,
                verify.coverage().name(), verify.entries(), verify.bytes(), null);
        }
        if (result instanceof TaskResult.RestoreQueued queued) {
            return new BackupPort.TaskResultView("restore_queued", queued.snapshot().snapshotId(), queued.targetId(),
                null, null, null, null, null, null, null, null);
        }
        if (result instanceof TaskResult.Restored restored) {
            return new BackupPort.TaskResultView("restored", restored.snapshot().snapshotId(), restored.targetId(),
                null, null, null, null, null, null, null, null);
        }
        if (result instanceof TaskResult.Deleted deleted) {
            return new BackupPort.TaskResultView("deleted", deleted.snapshot().snapshotId(), null,
                null, null, null, null, null, null, null, null);
        }
        if (result instanceof TaskResult.Failed failed) {
            return new BackupPort.TaskResultView("failed", null, null, null, null, null, null, null, null, null,
                failed.reason().name());
        }
        if (result instanceof TaskResult.Cancelled) {
            return new BackupPort.TaskResultView("cancelled", null, null, null, null, null, null, null, null, null,
                null);
        }
        if (result instanceof TaskResult.CommitUncertain) {
            return new BackupPort.TaskResultView("commit_uncertain", null, null, null, null, null, null, null, null,
                null, null);
        }
        return new BackupPort.TaskResultView("unknown", null, null, null, null, null, null, null, null, null, null);
    }

    static BackupRequest request(BackupPort.Command command) {
        if (command instanceof BackupPort.Command.Backup backup) {
            Optional<SnapshotRef> baseline = backup.baselineSnapshotId() == null
                ? Optional.empty()
                : Optional.of(new SnapshotRef(backup.repositoryId(), backup.baselineSnapshotId()));
            BackupRequest.BackupMode mode = parseMode(backup.mode());
            BackupRequest.Trigger trigger = new BackupRequest.Trigger("barusikozako_web", reason(backup.reason()),
                metadata(backup.reason()));
            return new BackupRequest.Backup(backup.repositoryId(), backup.sourceId(), trigger, mode, baseline);
        }
        if (command instanceof BackupPort.Command.Verify verify) {
            return new BackupRequest.Verify(snapshotRef(verify.repositoryId(), verify.snapshotId()),
                parseLevel(verify.level()));
        }
        if (command instanceof BackupPort.Command.Restore restore) {
            return new BackupRequest.Restore(snapshotRef(restore.repositoryId(), restore.snapshotId()),
                restore.targetId());
        }
        if (command instanceof BackupPort.Command.Delete delete) {
            return new BackupRequest.Delete(snapshotRef(delete.repositoryId(), delete.snapshotId()));
        }
        throw new IllegalArgumentException("unsupported command " + command);
    }

    static SnapshotRef snapshotRef(String repositoryId, String snapshotId) {
        return new SnapshotRef(repositoryId, snapshotId);
    }

    static TaskId taskId(String value) {
        return new TaskId(value);
    }

    private static BackupRequest.BackupMode parseMode(String mode) {
        if (mode == null || mode.isBlank()) return BackupRequest.BackupMode.CONFIGURED;
        try {
            return BackupRequest.BackupMode.valueOf(mode);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unsupported backup mode: " + mode);
        }
    }

    private static BackupRequest.VerificationLevel parseLevel(String level) {
        if (level == null || level.isBlank()) return BackupRequest.VerificationLevel.FULL;
        try {
            return BackupRequest.VerificationLevel.valueOf(level);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unsupported verification level: " + level);
        }
    }

    private static String reason(String note) {
        if (note == null || note.isBlank()) return "Web interface backup";
        String trimmed = note.strip();
        return trimmed.length() > 512 ? trimmed.substring(0, 512) : trimmed;
    }

    private static Map<String, String> metadata(String note) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("interface", "barusikozako_web");
        if (note != null && !note.isBlank()) {
            String trimmed = note.strip();
            metadata.put("note", trimmed.length() > 256 ? trimmed.substring(0, 256) : trimmed);
        }
        return metadata;
    }

    private static Long optionalLong(OptionalLong value) {
        return value.isPresent() ? value.getAsLong() : null;
    }
}
