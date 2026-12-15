package com.syncra.core.model;

import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of an active or completed chunked file transfer.
 */
public record FileTransferSession(
        UUID transferId,
        UUID peerId,
        Direction direction,
        String fileName,
        long totalBytes,
        long transferredBytes,
        int chunkSize,
        int totalChunks,
        Status status,
        String sha256Hex,
        Path localPath
) {
    public enum Status {
        OFFERED,
        IN_PROGRESS,
        VERIFYING,
        VERIFIED,
        CORRUPTED,
        REJECTED,
        FAILED
    }

    public FileTransferSession {
        Objects.requireNonNull(transferId, "transferId must not be null");
        Objects.requireNonNull(peerId, "peerId must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        Objects.requireNonNull(fileName, "fileName must not be null");
        Objects.requireNonNull(status, "status must not be null");
        if (totalBytes < 0) {
            throw new IllegalArgumentException("totalBytes must be >= 0");
        }
        if (transferredBytes < 0) {
            throw new IllegalArgumentException("transferredBytes must be >= 0");
        }
    }

    /**
     * Returns transfer progress in the range [0.0, 1.0].
     */
    public double progressFraction() {
        if (totalBytes == 0) {
            return status == Status.VERIFIED ? 1.0 : 0.0;
        }
        double fraction = (double) transferredBytes / (double) totalBytes;
        return Math.max(0.0, Math.min(1.0, fraction));
    }
}
