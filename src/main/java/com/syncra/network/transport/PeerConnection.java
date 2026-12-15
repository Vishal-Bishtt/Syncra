package com.syncra.network.transport;

import com.syncra.config.NetworkConfig;
import com.syncra.core.AppState;
import com.syncra.core.model.ChatMessage;
import com.syncra.core.model.Direction;
import com.syncra.core.model.PacketTraceEvent;
import com.syncra.core.model.SyncraEvent;
import com.syncra.crypto.IntegrityUtil;
import com.syncra.crypto.KeyExchangeManager;
import com.syncra.crypto.SessionCipher;
import com.syncra.protocol.Frame;
import com.syncra.protocol.FrameCodec;
import com.syncra.protocol.PacketType;
import com.syncra.protocol.ProtocolException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Manages a single peer-to-peer TCP connection: ephemeral X25519 handshake,
 * AES-256-GCM frame encryption/decryption, bounded backpressure outbound queue,
 * and dedicated reader/writer daemon threads.
 */
public final class PeerConnection implements AutoCloseable {

    private static final int HANDSHAKE_TIMEOUT_MS = 10_000;
    private static final String VERIFY_PREFIX = "SYNCRA-HANDSHAKE-OK:";

    private record OutboundMessage(PacketType type, byte[] plaintext) {}

    private record HandshakePayload(UUID peerId, String displayName, PublicKey publicKey) {}

    private final Socket socket;
    private final NetworkConfig config;
    private final AppState appState;
    private final boolean initiator;
    private final BufferedInputStream in;
    private final BufferedOutputStream out;
    private final BlockingQueue<OutboundMessage> outboundQueue =
            new ArrayBlockingQueue<>(NetworkConfig.OUTBOUND_QUEUE_CAPACITY);
    private final AtomicInteger outboundSeq = new AtomicInteger(1);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean closeNotified = new AtomicBoolean(false);

    private volatile FrameHandler fileFrameHandler;
    private volatile SessionCipher sessionCipher;
    private volatile UUID remotePeerId;
    private volatile String remoteDisplayName;
    private volatile String sasFingerprint;
    private Thread readerThread;
    private Thread writerThread;

    public PeerConnection(Socket socket, NetworkConfig config, AppState appState, boolean initiator)
            throws IOException {
        this.socket = Objects.requireNonNull(socket, "socket must not be null");
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.appState = Objects.requireNonNull(appState, "appState must not be null");
        this.initiator = initiator;
        this.socket.setTcpNoDelay(true);
        this.in = new BufferedInputStream(socket.getInputStream());
        this.out = new BufferedOutputStream(socket.getOutputStream());
    }

    public void setFileFrameHandler(FrameHandler fileFrameHandler) {
        this.fileFrameHandler = fileFrameHandler;
    }

    public boolean isInitiator() {
        return initiator;
    }

    public UUID getRemotePeerId() {
        return remotePeerId;
    }

    public String getRemoteDisplayName() {
        return remoteDisplayName;
    }

    public String getSasFingerprint() {
        return sasFingerprint;
    }

    public String getRemoteHostAddress() {
        return socket.getInetAddress().getHostAddress();
    }

    public int getRemotePort() {
        return socket.getPort();
    }

    public boolean isClosed() {
        return closed.get() || socket.isClosed();
    }

    /**
     * Executes the ephemeral X25519 ECDH handshake and mutual encrypted {@code HANDSHAKE_VERIFY} check.
     */
    public void performHandshake() throws IOException, GeneralSecurityException {
        socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        try {
            KeyPair ephemeral = KeyExchangeManager.generateEphemeralKeyPair();
            byte[] myHandshakeBytes = encodeHandshakePayload(
                    config.localPeerId(),
                    config.displayName(),
                    KeyExchangeManager.encodePublicKey(ephemeral.getPublic())
            );

            HandshakePayload remote;
            if (initiator) {
                Frame initFrame = Frame.plaintext(PacketType.HANDSHAKE_INIT, 0, myHandshakeBytes);
                writeFrameRaw(initFrame);
                emitTrace(Direction.OUTGOING, initFrame, initFrame.payload());

                Frame ackFrame = FrameCodec.decode(in);
                if (ackFrame.type() != PacketType.HANDSHAKE_ACK || ackFrame.isEncrypted()) {
                    throw new ProtocolException("Expected unencrypted HANDSHAKE_ACK, got " + ackFrame.type());
                }
                emitTrace(Direction.INCOMING, ackFrame, ackFrame.payload());
                remote = decodeHandshakePayload(ackFrame.payload());
            } else {
                Frame initFrame = FrameCodec.decode(in);
                if (initFrame.type() != PacketType.HANDSHAKE_INIT || initFrame.isEncrypted()) {
                    throw new ProtocolException("Expected unencrypted HANDSHAKE_INIT, got " + initFrame.type());
                }
                emitTrace(Direction.INCOMING, initFrame, initFrame.payload());
                remote = decodeHandshakePayload(initFrame.payload());

                Frame ackFrame = Frame.plaintext(PacketType.HANDSHAKE_ACK, 0, myHandshakeBytes);
                writeFrameRaw(ackFrame);
                emitTrace(Direction.OUTGOING, ackFrame, ackFrame.payload());
            }

            if (remote.peerId().equals(config.localPeerId())) {
                throw new ProtocolException("Refusing loopback self-connection");
            }

            KeyExchangeManager.SessionKeys keys = KeyExchangeManager.deriveSessionKeys(
                    ephemeral.getPrivate(),
                    ephemeral.getPublic(),
                    remote.publicKey(),
                    initiator
            );

            this.remotePeerId = remote.peerId();
            this.remoteDisplayName = remote.displayName();
            this.sasFingerprint = keys.sasFingerprint();
            this.sessionCipher = new SessionCipher(keys);

            byte[] expectedVerify = (VERIFY_PREFIX + sasFingerprint).getBytes(StandardCharsets.UTF_8);

            if (initiator) {
                sendAndVerifyProof(expectedVerify);
                receiveAndVerifyProof(expectedVerify);
            } else {
                receiveAndVerifyProof(expectedVerify);
                sendAndVerifyProof(expectedVerify);
            }

            socket.setSoTimeout(0);
        } catch (IOException | GeneralSecurityException | RuntimeException ex) {
            close();
            throw ex;
        }
    }

    private void sendAndVerifyProof(byte[] expectedVerify) throws IOException, GeneralSecurityException {
        int seq = outboundSeq.getAndIncrement();
        Frame verifyFrame = sessionCipher.encryptFrame(PacketType.HANDSHAKE_VERIFY, seq, expectedVerify);
        writeFrameRaw(verifyFrame);
        emitTrace(Direction.OUTGOING, verifyFrame, verifyFrame.payload());
    }

    private void receiveAndVerifyProof(byte[] expectedVerify) throws IOException, GeneralSecurityException {
        Frame peerVerify = FrameCodec.decode(in);
        if (peerVerify.type() != PacketType.HANDSHAKE_VERIFY || !peerVerify.isEncrypted()) {
            throw new ProtocolException("Expected encrypted HANDSHAKE_VERIFY, got " + peerVerify.type());
        }
        emitTrace(Direction.INCOMING, peerVerify, peerVerify.payload());
        byte[] decrypted = sessionCipher.decryptFrame(peerVerify);
        if (!IntegrityUtil.constantTimeEquals(expectedVerify, decrypted)) {
            throw new GeneralSecurityException("HANDSHAKE_VERIFY transcript proof mismatch");
        }
    }

    private synchronized void writeFrameRaw(Frame frame) throws IOException {
        FrameCodec.encode(frame, out);
    }

    /**
     * Starts dedicated reader and writer daemon threads for this authenticated session.
     */
    public void startIoLoops(Consumer<String> onClosed) {
        Objects.requireNonNull(onClosed, "onClosed must not be null");
        String shortId = remotePeerId != null ? remotePeerId.toString().substring(0, 8) : "unknown";

        this.writerThread = new Thread(() -> writerLoop(onClosed), "syncra-tcp-writer-" + shortId);
        this.writerThread.setDaemon(true);
        this.writerThread.start();

        this.readerThread = new Thread(() -> readerLoop(onClosed), "syncra-tcp-reader-" + shortId);
        this.readerThread.setDaemon(true);
        this.readerThread.start();
    }

    /**
     * Enqueues an outbound message for encryption and transmission. Blocks when the
     * bounded queue is full, enforcing natural backpressure on file senders.
     */
    public void sendEncrypted(PacketType type, byte[] plaintext) throws InterruptedException {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(plaintext, "plaintext must not be null");
        if (isClosed()) {
            throw new IllegalStateException("PeerConnection is closed");
        }
        outboundQueue.put(new OutboundMessage(type, plaintext));
    }

    /**
     * Records an outgoing chat message in {@link AppState} and enqueues it for encrypted delivery.
     */
    public ChatMessage sendChatMessage(String text) throws InterruptedException {
        Objects.requireNonNull(text, "text must not be null");
        UUID peerId = Objects.requireNonNull(remotePeerId, "Handshake not completed");
        UUID messageId = UUID.randomUUID();
        Instant now = Instant.now();

        ChatMessage message = new ChatMessage(
                messageId, peerId, Direction.OUTGOING, text, now, ChatMessage.DeliveryStatus.SENT);
        appState.addMessage(message);

        byte[] payload = encodeChatPayload(messageId, now.toEpochMilli(), text);
        sendEncrypted(PacketType.CHAT_TEXT, payload);
        return message;
    }

    private void writerLoop(Consumer<String> onClosed) {
        try {
            while (!closed.get()) {
                OutboundMessage msg = outboundQueue.take();
                int seq = outboundSeq.getAndIncrement();
                Frame frame = sessionCipher.encryptFrame(msg.type(), seq, msg.plaintext());
                writeFrameRaw(frame);
                emitTrace(Direction.OUTGOING, frame, frame.payload());
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (IOException | GeneralSecurityException ex) {
            notifyClosedOnce(onClosed, "Write failed: " + ex.getMessage());
        }
    }

    private void readerLoop(Consumer<String> onClosed) {
        try {
            while (!closed.get()) {
                Frame frame = FrameCodec.decode(in);
                if (!frame.isEncrypted()) {
                    throw new ProtocolException(
                            "Rejected unencrypted frame post-handshake: " + frame.type());
                }
                emitTrace(Direction.INCOMING, frame, frame.payload());
                byte[] plaintext = sessionCipher.decryptFrame(frame);
                dispatchFrame(frame, plaintext);
            }
        } catch (EOFException eof) {
            notifyClosedOnce(onClosed, "Peer disconnected");
        } catch (IOException | GeneralSecurityException ex) {
            if (!closed.get()) {
                notifyClosedOnce(onClosed, "Connection error: " + ex.getMessage());
            } else {
                notifyClosedOnce(onClosed, "Connection closed");
            }
        }
    }

    private void dispatchFrame(Frame frame, byte[] plaintext) throws ProtocolException {
        switch (frame.type()) {
            case CHAT_TEXT -> {
                ChatMessage incoming = decodeChatPayload(remotePeerId, plaintext);
                appState.addMessage(incoming);
            }
            case PING -> {
                try {
                    sendEncrypted(PacketType.PONG, plaintext);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (IllegalStateException ignored) {
                    // Connection closed while replying to PING
                }
            }
            case PONG -> {
                // Keepalive acknowledged
            }
            case FILE_OFFER, FILE_ACCEPT, FILE_REJECT, FILE_CHUNK, FILE_COMPLETE, FILE_VERIFY_RESULT -> {
                FrameHandler handler = this.fileFrameHandler;
                if (handler != null) {
                    handler.handle(this, frame, plaintext);
                }
            }
            case HANDSHAKE_INIT, HANDSHAKE_ACK, HANDSHAKE_VERIFY ->
                    throw new ProtocolException("Unexpected handshake frame in active session: " + frame.type());
        }
    }

    private void notifyClosedOnce(Consumer<String> onClosed, String reason) {
        close();
        if (closeNotified.compareAndSet(false, true)) {
            onClosed.accept(reason);
        }
    }

    private void emitTrace(Direction direction, Frame frame, byte[] wirePayload) {
        String addr = getRemoteHostAddress() + ":" + getRemotePort();
        appState.eventBus().publish(new SyncraEvent.PacketTraced(new PacketTraceEvent(
                Instant.now(),
                direction,
                "TCP",
                addr,
                frame.type().name(),
                frame.payloadLength(),
                frame.isEncrypted(),
                IntegrityUtil.toHexPreview(wirePayload, 16)
        )));
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        if (writerThread != null) {
            writerThread.interrupt();
        }
        if (readerThread != null) {
            readerThread.interrupt();
        }
    }

    // --- Wire payload codecs ---

    private static byte[] encodeHandshakePayload(UUID peerId, String displayName, byte[] pubKeyBytes) {
        byte[] nameBytes = displayName.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(16 + 2 + nameBytes.length + 2 + pubKeyBytes.length);
        buf.putLong(peerId.getMostSignificantBits());
        buf.putLong(peerId.getLeastSignificantBits());
        buf.putShort((short) nameBytes.length);
        buf.put(nameBytes);
        buf.putShort((short) pubKeyBytes.length);
        buf.put(pubKeyBytes);
        return buf.array();
    }

    private static HandshakePayload decodeHandshakePayload(byte[] data)
            throws ProtocolException, GeneralSecurityException {
        if (data.length < 20) {
            throw new ProtocolException("Truncated handshake payload: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID peerId = new UUID(buf.getLong(), buf.getLong());

        int nameLen = Short.toUnsignedInt(buf.getShort());
        if (nameLen < 1 || nameLen > NetworkConfig.MAX_DISPLAY_NAME_BYTES || buf.remaining() < nameLen + 2) {
            throw new ProtocolException("Invalid handshake displayName length: " + nameLen);
        }
        byte[] nameBytes = new byte[nameLen];
        buf.get(nameBytes);
        String displayName = new String(nameBytes, StandardCharsets.UTF_8);

        int keyLen = Short.toUnsignedInt(buf.getShort());
        if (keyLen < 1 || buf.remaining() != keyLen) {
            throw new ProtocolException("Invalid handshake publicKey length: " + keyLen);
        }
        byte[] keyBytes = new byte[keyLen];
        buf.get(keyBytes);
        PublicKey pubKey = KeyExchangeManager.decodePublicKey(keyBytes);

        return new HandshakePayload(peerId, displayName, pubKey);
    }

    private static byte[] encodeChatPayload(UUID messageId, long epochMillis, String text) {
        byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(16 + 8 + textBytes.length);
        buf.putLong(messageId.getMostSignificantBits());
        buf.putLong(messageId.getLeastSignificantBits());
        buf.putLong(epochMillis);
        buf.put(textBytes);
        return buf.array();
    }

    private static ChatMessage decodeChatPayload(UUID peerId, byte[] data) throws ProtocolException {
        if (data.length < 24) {
            throw new ProtocolException("Truncated CHAT_TEXT payload: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID messageId = new UUID(buf.getLong(), buf.getLong());
        long epochMillis = buf.getLong();
        byte[] textBytes = new byte[buf.remaining()];
        buf.get(textBytes);
        String text = new String(textBytes, StandardCharsets.UTF_8);
        return new ChatMessage(
                messageId,
                peerId,
                Direction.INCOMING,
                text,
                Instant.ofEpochMilli(epochMillis),
                ChatMessage.DeliveryStatus.DELIVERED
        );
    }
}
