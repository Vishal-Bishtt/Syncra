package com.syncra.network.transfer;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.model.FileTransferSession;
import com.syncra.network.transport.ConnectionManager;
import com.syncra.network.transport.FrameHandler;
import com.syncra.network.transport.PeerConnection;
import com.syncra.protocol.Frame;
import com.syncra.protocol.ProtocolException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Facade integrating {@link FileSender} and {@link FileReceiver} with {@link ConnectionManager}
 * to handle all {@code FILE_*} protocol frames.
 */
public final class FileTransferManager implements FrameHandler, AutoCloseable {

    private final ConnectionManager connectionManager;
    private final FileSender fileSender;
    private final FileReceiver fileReceiver;

    public FileTransferManager(
            NetworkConfig config,
            AppState appState,
            ConnectionManager connectionManager
    ) {
        Objects.requireNonNull(config, "config must not be null");
        Objects.requireNonNull(appState, "appState must not be null");
        this.connectionManager = Objects.requireNonNull(connectionManager, "connectionManager must not be null");
        this.fileSender = new FileSender(appState);
        this.fileReceiver = new FileReceiver(appState, config.downloadDirectory());
        this.connectionManager.setFileFrameHandler(this);
    }

    public FileTransferSession offerFile(UUID peerId, Path file)
            throws IOException, InterruptedException {
        PeerConnection conn = connectionManager.getConnection(peerId)
                .orElseThrow(() -> new IllegalStateException("No active connection to peer: " + peerId));
        return fileSender.offerFile(conn, file);
    }

    public void acceptTransfer(UUID transferId) throws IOException, InterruptedException {
        fileReceiver.acceptTransfer(transferId);
    }

    public void acceptTransfer(UUID transferId, Path targetDir) throws IOException, InterruptedException {
        fileReceiver.acceptTransfer(transferId, targetDir);
    }

    public void rejectTransfer(UUID transferId) throws InterruptedException {
        fileReceiver.rejectTransfer(transferId);
    }

    @Override
    public void handle(PeerConnection connection, Frame frame, byte[] plaintext) {
        try {
            switch (frame.type()) {
                case FILE_OFFER -> fileReceiver.onFileOffer(connection, FileProtocolCodec.decodeOffer(plaintext));
                case FILE_ACCEPT -> {
                    FileProtocolCodec.FileAccept accept = FileProtocolCodec.decodeAccept(plaintext);
                    fileSender.onFileAccept(accept.transferId(), accept.startChunkIndex());
                }
                case FILE_REJECT -> fileSender.onFileReject(FileProtocolCodec.decodeReject(plaintext));
                case FILE_CHUNK -> fileReceiver.onFileChunk(FileProtocolCodec.decodeChunk(plaintext));
                case FILE_COMPLETE -> fileReceiver.onFileComplete(connection, FileProtocolCodec.decodeComplete(plaintext));
                case FILE_VERIFY_RESULT -> {
                    FileProtocolCodec.FileVerifyResult res = FileProtocolCodec.decodeVerifyResult(plaintext);
                    fileSender.onFileVerifyResult(res.transferId(), res.ok());
                }
                default -> {
                    // Ignore non-file frames
                }
            }
        } catch (ProtocolException ignored) {
            // Malformed file control frame ignored safely
        }
    }

    @Override
    public void close() {
        fileSender.close();
        fileReceiver.close();
    }
}
