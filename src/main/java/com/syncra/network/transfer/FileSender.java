package com.syncra.network.transfer;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.model.Direction;
import com.syncra.core.model.FileTransferSession;
import com.syncra.crypto.IntegrityUtil;
import com.syncra.network.transport.PeerConnection;
import com.syncra.protocol.PacketType;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Streams outgoing files in fixed 64 KB chunks into the peer's bounded outbound queue,
 * computing an incremental SHA-256 digest and throttling UI progress updates.
 */
public final class FileSender implements AutoCloseable {

    private static final long THROTTLE_NANOS = NetworkConfig.UI_PROGRESS_THROTTLE_MS * 1_000_000L;

    private static final class OutgoingTransfer {
        final UUID transferId;
        final PeerConnection connection;
        final Path sourceFile;
        final String fileName;
        final long totalBytes;
        final int chunkSize;
        final int totalChunks;
        volatile FileTransferSession.Status status = FileTransferSession.Status.OFFERED;
        volatile String sha256Hex;

        OutgoingTransfer(
                UUID transferId,
                PeerConnection connection,
                Path sourceFile,
                String fileName,
                long totalBytes,
                int chunkSize,
                int totalChunks
        ) {
            this.transferId = transferId;
            this.connection = connection;
            this.sourceFile = sourceFile;
            this.fileName = fileName;
            this.totalBytes = totalBytes;
            this.chunkSize = chunkSize;
            this.totalChunks = totalChunks;
        }

        FileTransferSession toSession(long transferredBytes, FileTransferSession.Status newStatus) {
            this.status = newStatus;
            return new FileTransferSession(
                    transferId,
                    connection.getRemotePeerId(),
                    Direction.OUTGOING,
                    fileName,
                    totalBytes,
                    transferredBytes,
                    chunkSize,
                    totalChunks,
                    newStatus,
                    sha256Hex,
                    sourceFile
            );
        }
    }

    private final AppState appState;
    private final ConcurrentHashMap<UUID, OutgoingTransfer> outgoingTransfers = new ConcurrentHashMap<>();
    private final AtomicInteger threadCounter = new AtomicInteger(1);
    private final ExecutorService senderPool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "syncra-file-sender-" + threadCounter.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    public FileSender(AppState appState) {
        this.appState = Objects.requireNonNull(appState, "appState must not be null");
    }

    /**
     * Initiates a file transfer by sending {@code FILE_OFFER} to the peer.
     */
    public FileTransferSession offerFile(PeerConnection conn, Path file)
            throws IOException, InterruptedException {
        Objects.requireNonNull(conn, "conn must not be null");
        Objects.requireNonNull(file, "file must not be null");
        if (!Files.isRegularFile(file)) {
            throw new IOException("Not a regular file: " + file);
        }

        UUID transferId = UUID.randomUUID();
        String fileName = file.getFileName().toString();
        long totalBytes = Files.size(file);
        int chunkSize = NetworkConfig.CHUNK_SIZE_BYTES;
        int totalChunks = totalBytes == 0 ? 0 : (int) ((totalBytes + chunkSize - 1) / chunkSize);

        OutgoingTransfer tx = new OutgoingTransfer(
                transferId, conn, file, fileName, totalBytes, chunkSize, totalChunks);
        outgoingTransfers.put(transferId, tx);

        FileTransferSession session = tx.toSession(0L, FileTransferSession.Status.OFFERED);
        appState.upsertTransfer(session);

        byte[] offerPayload = FileProtocolCodec.encodeOffer(
                new FileProtocolCodec.FileOffer(transferId, totalBytes, chunkSize, totalChunks, fileName));
        conn.sendEncrypted(PacketType.FILE_OFFER, offerPayload);
        return session;
    }

    /**
     * Handles peer acceptance and begins streaming chunks on {@code senderPool}.
     */
    public void onFileAccept(UUID transferId, int startChunkIndex) {
        OutgoingTransfer tx = outgoingTransfers.get(transferId);
        if (tx == null) {
            return;
        }
        senderPool.submit(() -> streamFile(tx, startChunkIndex));
    }

    public void onFileReject(UUID transferId) {
        OutgoingTransfer tx = outgoingTransfers.remove(transferId);
        if (tx != null) {
            appState.upsertTransfer(tx.toSession(0L, FileTransferSession.Status.REJECTED));
        }
    }

    public void onFileVerifyResult(UUID transferId, boolean ok) {
        OutgoingTransfer tx = outgoingTransfers.remove(transferId);
        if (tx != null) {
            FileTransferSession.Status finalStatus = ok
                    ? FileTransferSession.Status.VERIFIED
                    : FileTransferSession.Status.CORRUPTED;
            appState.upsertTransfer(tx.toSession(tx.totalBytes, finalStatus));
        }
    }

    private void streamFile(OutgoingTransfer tx, int startChunkIndex) {
        appState.upsertTransfer(tx.toSession(0L, FileTransferSession.Status.IN_PROGRESS));
        MessageDigest sha256 = IntegrityUtil.newSha256();
        byte[] buffer = new byte[tx.chunkSize];
        long sentBytes = 0L;
        int chunkIndex = Math.max(0, startChunkIndex);
        long lastUiUpdateNanos = System.nanoTime();

        try (BufferedInputStream bis = new BufferedInputStream(Files.newInputStream(tx.sourceFile), tx.chunkSize)) {
            int read;
            while ((read = bis.read(buffer)) != -1) {
                sha256.update(buffer, 0, read);
                byte[] chunkPayload = FileProtocolCodec.encodeChunk(tx.transferId, chunkIndex++, buffer, read);
                tx.connection.sendEncrypted(PacketType.FILE_CHUNK, chunkPayload);
                sentBytes += read;

                long now = System.nanoTime();
                if (now - lastUiUpdateNanos >= THROTTLE_NANOS) {
                    appState.upsertTransfer(tx.toSession(sentBytes, FileTransferSession.Status.IN_PROGRESS));
                    lastUiUpdateNanos = now;
                }
            }

            byte[] digest = sha256.digest();
            tx.sha256Hex = IntegrityUtil.toHex(digest);
            appState.upsertTransfer(tx.toSession(sentBytes, FileTransferSession.Status.VERIFYING));
            tx.connection.sendEncrypted(
                    PacketType.FILE_COMPLETE,
                    FileProtocolCodec.encodeComplete(tx.transferId, digest)
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            outgoingTransfers.remove(tx.transferId);
            appState.upsertTransfer(tx.toSession(sentBytes, FileTransferSession.Status.FAILED));
        } catch (IOException | RuntimeException ex) {
            outgoingTransfers.remove(tx.transferId);
            appState.upsertTransfer(tx.toSession(sentBytes, FileTransferSession.Status.FAILED));
        }
    }

    @Override
    public void close() {
        senderPool.shutdownNow();
        outgoingTransfers.clear();
    }
}
