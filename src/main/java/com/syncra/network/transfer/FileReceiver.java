package com.syncra.network.transfer;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.model.Direction;
import com.syncra.core.model.FileTransferSession;
import com.syncra.crypto.IntegrityUtil;
import com.syncra.network.transport.PeerConnection;
import com.syncra.protocol.PacketType;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Receives incoming file offers, stages chunks into {@code .syncra.part} temporary files,
 * and atomically commits only after end-to-end SHA-256 verification succeeds.
 */
public final class FileReceiver implements AutoCloseable {

    private static final long THROTTLE_NANOS = NetworkConfig.UI_PROGRESS_THROTTLE_MS * 1_000_000L;

    private static final class IncomingTransfer {
        final UUID transferId;
        final PeerConnection connection;
        final String fileName;
        final long totalBytes;
        final int chunkSize;
        final int totalChunks;
        final MessageDigest sha256 = IntegrityUtil.newSha256();

        volatile boolean accepted;
        Path finalPath;
        Path partPath;
        BufferedOutputStream out;
        long receivedBytes;
        int expectedChunkIndex;
        long lastUiUpdateNanos = System.nanoTime();
        String sha256Hex;

        IncomingTransfer(
                UUID transferId,
                PeerConnection connection,
                String fileName,
                long totalBytes,
                int chunkSize,
                int totalChunks
        ) {
            this.transferId = transferId;
            this.connection = connection;
            this.fileName = fileName;
            this.totalBytes = totalBytes;
            this.chunkSize = chunkSize;
            this.totalChunks = totalChunks;
        }

        FileTransferSession toSession(FileTransferSession.Status status) {
            return new FileTransferSession(
                    transferId,
                    connection.getRemotePeerId(),
                    Direction.INCOMING,
                    fileName,
                    totalBytes,
                    receivedBytes,
                    chunkSize,
                    totalChunks,
                    status,
                    sha256Hex,
                    status == FileTransferSession.Status.VERIFIED ? finalPath : null
            );
        }

        synchronized void closeAndDeletePartQuietly() {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
                out = null;
            }
            if (partPath != null) {
                try {
                    Files.deleteIfExists(partPath);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private final AppState appState;
    private final Path defaultDownloadDir;
    private final ConcurrentHashMap<UUID, IncomingTransfer> incomingTransfers = new ConcurrentHashMap<>();

    public FileReceiver(AppState appState, Path defaultDownloadDir) {
        this.appState = Objects.requireNonNull(appState, "appState must not be null");
        this.defaultDownloadDir = Objects.requireNonNull(defaultDownloadDir, "defaultDownloadDir must not be null");
    }

    public void onFileOffer(PeerConnection conn, FileProtocolCodec.FileOffer offer) {
        String safeName = FileProtocolCodec.sanitizeFileName(offer.fileName());
        IncomingTransfer tx = new IncomingTransfer(
                offer.transferId(),
                conn,
                safeName,
                offer.fileSize(),
                offer.chunkSize(),
                offer.totalChunks()
        );
        incomingTransfers.put(offer.transferId(), tx);
        appState.upsertTransfer(tx.toSession(FileTransferSession.Status.OFFERED));
    }

    public void acceptTransfer(UUID transferId) throws IOException, InterruptedException {
        acceptTransfer(transferId, defaultDownloadDir);
    }

    public void acceptTransfer(UUID transferId, Path targetDir) throws IOException, InterruptedException {
        Objects.requireNonNull(transferId, "transferId must not be null");
        Objects.requireNonNull(targetDir, "targetDir must not be null");

        IncomingTransfer tx = incomingTransfers.get(transferId);
        if (tx == null) {
            throw new IllegalStateException("Unknown transferId: " + transferId);
        }

        synchronized (tx) {
            if (tx.accepted) {
                return;
            }
            Files.createDirectories(targetDir);
            tx.finalPath = resolveUniquePath(targetDir, tx.fileName);
            String shortId = transferId.toString().substring(0, 8);
            tx.partPath = targetDir.resolve(tx.fileName + "." + shortId + ".syncra.part");
            tx.out = new BufferedOutputStream(Files.newOutputStream(tx.partPath), tx.chunkSize);
            tx.accepted = true;
        }

        appState.upsertTransfer(tx.toSession(FileTransferSession.Status.IN_PROGRESS));
        tx.connection.sendEncrypted(
                PacketType.FILE_ACCEPT,
                FileProtocolCodec.encodeAccept(transferId, 0)
        );
    }

    public void rejectTransfer(UUID transferId) throws InterruptedException {
        Objects.requireNonNull(transferId, "transferId must not be null");
        IncomingTransfer tx = incomingTransfers.remove(transferId);
        if (tx == null) {
            return;
        }
        tx.closeAndDeletePartQuietly();
        appState.upsertTransfer(tx.toSession(FileTransferSession.Status.REJECTED));
        tx.connection.sendEncrypted(PacketType.FILE_REJECT, FileProtocolCodec.encodeReject(transferId));
    }

    public void onFileChunk(FileProtocolCodec.FileChunk chunk) {
        IncomingTransfer tx = incomingTransfers.get(chunk.transferId());
        if (tx == null) {
            return;
        }
        synchronized (tx) {
            if (!tx.accepted || tx.out == null) {
                return;
            }
            if (chunk.chunkIndex() != tx.expectedChunkIndex) {
                failTransfer(tx);
                return;
            }
            try {
                byte[] data = chunk.data();
                tx.out.write(data);
                tx.sha256.update(data);
                tx.receivedBytes += data.length;
                tx.expectedChunkIndex++;

                long now = System.nanoTime();
                if (now - tx.lastUiUpdateNanos >= THROTTLE_NANOS) {
                    appState.upsertTransfer(tx.toSession(FileTransferSession.Status.IN_PROGRESS));
                    tx.lastUiUpdateNanos = now;
                }
            } catch (IOException ex) {
                failTransfer(tx);
            }
        }
    }

    public void onFileComplete(PeerConnection conn, FileProtocolCodec.FileComplete complete) {
        IncomingTransfer tx = incomingTransfers.remove(complete.transferId());
        if (tx == null) {
            return;
        }

        boolean verified = false;
        synchronized (tx) {
            try {
                if (tx.out != null) {
                    tx.out.flush();
                    tx.out.close();
                    tx.out = null;
                }
                byte[] actualDigest = tx.sha256.digest();
                tx.sha256Hex = IntegrityUtil.toHex(actualDigest);

                boolean digestOk = IntegrityUtil.constantTimeEquals(complete.sha256Digest(), actualDigest);
                boolean sizeOk = tx.receivedBytes == tx.totalBytes;

                if (tx.accepted && digestOk && sizeOk && tx.partPath != null && tx.finalPath != null) {
                    Files.move(tx.partPath, tx.finalPath, StandardCopyOption.REPLACE_EXISTING);
                    verified = true;
                } else {
                    tx.closeAndDeletePartQuietly();
                }
            } catch (IOException ex) {
                tx.closeAndDeletePartQuietly();
                verified = false;
            }
        }

        FileTransferSession.Status finalStatus = verified
                ? FileTransferSession.Status.VERIFIED
                : FileTransferSession.Status.CORRUPTED;
        appState.upsertTransfer(tx.toSession(finalStatus));

        try {
            conn.sendEncrypted(
                    PacketType.FILE_VERIFY_RESULT,
                    FileProtocolCodec.encodeVerifyResult(complete.transferId(), verified)
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IllegalStateException ignored) {
            // Connection closed before verify result could be sent
        }
    }

    private void failTransfer(IncomingTransfer tx) {
        incomingTransfers.remove(tx.transferId);
        tx.closeAndDeletePartQuietly();
        appState.upsertTransfer(tx.toSession(FileTransferSession.Status.FAILED));
    }

    private static Path resolveUniquePath(Path dir, String fileName) {
        Path candidate = dir.resolve(fileName);
        if (!Files.exists(candidate)) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        int index = 1;
        while (Files.exists(candidate)) {
            candidate = dir.resolve(stem + " (" + index + ")" + ext);
            index++;
        }
        return candidate;
    }

    @Override
    public void close() {
        for (IncomingTransfer tx : incomingTransfers.values()) {
            tx.closeAndDeletePartQuietly();
        }
        incomingTransfers.clear();
    }
}
