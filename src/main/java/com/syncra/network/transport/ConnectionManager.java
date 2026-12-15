package com.syncra.network.transport;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.Peer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates incoming/outgoing TCP peer connections, X25519 handshakes,
 * deterministic simultaneous-connect glare resolution, and session lifecycle.
 */
public final class ConnectionManager implements AutoCloseable {

    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final NetworkConfig config;
    private final AppState appState;
    private final TcpServer tcpServer;
    private final ConcurrentHashMap<UUID, PeerConnection> activeConnections = new ConcurrentHashMap<>();
    private final ExecutorService handshakePool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "syncra-handshake");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile FrameHandler fileFrameHandler;

    public ConnectionManager(NetworkConfig config, AppState appState) {
        this(config, appState, config.tcpPort());
    }

    /**
     * Allows binding to port {@code 0} (ephemeral) in integration tests.
     */
    public ConnectionManager(NetworkConfig config, AppState appState, int bindTcpPort) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.appState = Objects.requireNonNull(appState, "appState must not be null");
        this.tcpServer = new TcpServer(bindTcpPort, this::handleIncomingSocket);
    }

    public void start() throws IOException {
        tcpServer.start();
    }

    public int getListeningPort() {
        return tcpServer.getLocalPort();
    }

    public void setFileFrameHandler(FrameHandler handler) {
        this.fileFrameHandler = handler;
        for (PeerConnection conn : activeConnections.values()) {
            conn.setFileFrameHandler(handler);
        }
    }

    /**
     * Initiates an outbound TCP connection + X25519 handshake to {@code host:port}.
     */
    public CompletableFuture<PeerConnection> connectToPeer(String host, int port) {
        Objects.requireNonNull(host, "host must not be null");
        return CompletableFuture.supplyAsync(() -> {
            if (closed.get()) {
                throw new IllegalStateException("ConnectionManager is closed");
            }
            try {
                Socket socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                PeerConnection conn = new PeerConnection(socket, config, appState, true);
                conn.setFileFrameHandler(fileFrameHandler);
                conn.performHandshake();
                return registerAndActivate(conn, port);
            } catch (IOException | GeneralSecurityException ex) {
                throw new CompletionException(ex);
            }
        }, handshakePool);
    }

    private void handleIncomingSocket(Socket socket) {
        if (closed.get()) {
            closeQuietly(socket);
            return;
        }
        handshakePool.submit(() -> {
            try {
                PeerConnection conn = new PeerConnection(socket, config, appState, false);
                conn.setFileFrameHandler(fileFrameHandler);
                conn.performHandshake();
                registerAndActivate(conn, socket.getPort());
            } catch (IOException | GeneralSecurityException ex) {
                closeQuietly(socket);
            }
        });
    }

    /**
     * Registers an authenticated {@link PeerConnection} using a deterministic UUID tie-breaker
     * when both peers connect simultaneously (glare).
     */
    private PeerConnection registerAndActivate(PeerConnection candidate, int peerPortHint) {
        UUID remoteId = candidate.getRemotePeerId();
        boolean keepInitiator = config.localPeerId().compareTo(remoteId) > 0;

        PeerConnection[] replaced = new PeerConnection[1];
        PeerConnection[] rejected = new PeerConnection[1];

        PeerConnection winner = activeConnections.compute(remoteId, (id, existing) -> {
            if (existing == null || existing.isClosed()) {
                return candidate;
            }
            if (candidate.isInitiator() == keepInitiator && existing.isInitiator() != keepInitiator) {
                replaced[0] = existing;
                return candidate;
            }
            rejected[0] = candidate;
            return existing;
        });

        if (rejected[0] != null) {
            rejected[0].close();
            return winner;
        }

        if (replaced[0] != null) {
            replaced[0].close();
        }

        int effectiveTcpPort = appState.getPeer(remoteId)
                .map(Peer::tcpPort)
                .orElse(peerPortHint);

        appState.upsertPeer(new Peer(
                remoteId,
                candidate.getRemoteDisplayName(),
                candidate.getRemoteHostAddress(),
                effectiveTcpPort,
                Instant.now(),
                Peer.Status.CONNECTED
        ));
        appState.recordSessionEstablished(remoteId, candidate.getSasFingerprint());

        candidate.startIoLoops(reason -> {
            if (activeConnections.remove(remoteId, candidate)) {
                appState.recordSessionClosed(remoteId, reason);
            }
        });

        return candidate;
    }

    public Optional<PeerConnection> getConnection(UUID peerId) {
        Objects.requireNonNull(peerId, "peerId must not be null");
        PeerConnection conn = activeConnections.get(peerId);
        if (conn == null || conn.isClosed()) {
            return Optional.empty();
        }
        return Optional.of(conn);
    }

    public ChatMessage sendChatMessage(UUID peerId, String text) throws InterruptedException {
        PeerConnection conn = getConnection(peerId)
                .orElseThrow(() -> new IllegalStateException("No active connection to peer: " + peerId));
        return conn.sendChatMessage(text);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        tcpServer.close();
        for (PeerConnection conn : activeConnections.values()) {
            conn.close();
        }
        activeConnections.clear();
        handshakePool.shutdownNow();
    }
}
