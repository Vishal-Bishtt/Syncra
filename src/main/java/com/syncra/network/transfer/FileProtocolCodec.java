package com.syncra.network.transfer;

import com.syncra.protocol.ProtocolException;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Binary payload codecs for Syncra's file transfer opcodes ({@code 0x20}–{@code 0x25})
 * plus filename sanitization to prevent directory traversal.
 */
public final class FileProtocolCodec {

    private static final int SHA256_BYTES = 32;

    private FileProtocolCodec() {
    }

    public record FileOffer(UUID transferId, long fileSize, int chunkSize, int totalChunks, String fileName) {}

    public record FileAccept(UUID transferId, int startChunkIndex) {}

    public record FileChunk(UUID transferId, int chunkIndex, byte[] data) {
        public FileChunk {
            Objects.requireNonNull(transferId, "transferId must not be null");
            Objects.requireNonNull(data, "data must not be null");
        }
    }

    public record FileComplete(UUID transferId, byte[] sha256Digest) {
        public FileComplete {
            Objects.requireNonNull(transferId, "transferId must not be null");
            Objects.requireNonNull(sha256Digest, "sha256Digest must not be null");
        }
    }

    public record FileVerifyResult(UUID transferId, boolean ok) {}

    // --- Encoders ---

    public static byte[] encodeOffer(FileOffer offer) {
        byte[] nameBytes = offer.fileName().getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(16 + 8 + 4 + 4 + 2 + nameBytes.length);
        putUuid(buf, offer.transferId());
        buf.putLong(offer.fileSize());
        buf.putInt(offer.chunkSize());
        buf.putInt(offer.totalChunks());
        buf.putShort((short) nameBytes.length);
        buf.put(nameBytes);
        return buf.array();
    }

    public static byte[] encodeAccept(UUID transferId, int startChunkIndex) {
        ByteBuffer buf = ByteBuffer.allocate(20);
        putUuid(buf, transferId);
        buf.putInt(startChunkIndex);
        return buf.array();
    }

    public static byte[] encodeReject(UUID transferId) {
        ByteBuffer buf = ByteBuffer.allocate(16);
        putUuid(buf, transferId);
        return buf.array();
    }

    public static byte[] encodeChunk(UUID transferId, int chunkIndex, byte[] data, int length) {
        ByteBuffer buf = ByteBuffer.allocate(16 + 4 + length);
        putUuid(buf, transferId);
        buf.putInt(chunkIndex);
        buf.put(data, 0, length);
        return buf.array();
    }

    public static byte[] encodeComplete(UUID transferId, byte[] sha256Digest) {
        if (sha256Digest.length != SHA256_BYTES) {
            throw new IllegalArgumentException("SHA-256 digest must be 32 bytes");
        }
        ByteBuffer buf = ByteBuffer.allocate(16 + SHA256_BYTES);
        putUuid(buf, transferId);
        buf.put(sha256Digest);
        return buf.array();
    }

    public static byte[] encodeVerifyResult(UUID transferId, boolean ok) {
        ByteBuffer buf = ByteBuffer.allocate(17);
        putUuid(buf, transferId);
        buf.put((byte) (ok ? 0x00 : 0x01));
        return buf.array();
    }

    // --- Decoders ---

    public static FileOffer decodeOffer(byte[] data) throws ProtocolException {
        if (data.length < 34) {
            throw new ProtocolException("Truncated FILE_OFFER payload: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID transferId = getUuid(buf);
        long fileSize = buf.getLong();
        int chunkSize = buf.getInt();
        int totalChunks = buf.getInt();
        int nameLen = Short.toUnsignedInt(buf.getShort());
        if (fileSize < 0 || chunkSize <= 0 || totalChunks < 0 || nameLen < 1 || buf.remaining() != nameLen) {
            throw new ProtocolException("Invalid FILE_OFFER fields");
        }
        byte[] nameBytes = new byte[nameLen];
        buf.get(nameBytes);
        String rawName = new String(nameBytes, StandardCharsets.UTF_8);
        return new FileOffer(transferId, fileSize, chunkSize, totalChunks, sanitizeFileName(rawName));
    }

    public static FileAccept decodeAccept(byte[] data) throws ProtocolException {
        if (data.length != 20) {
            throw new ProtocolException("Invalid FILE_ACCEPT length: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID transferId = getUuid(buf);
        int startChunk = buf.getInt();
        return new FileAccept(transferId, startChunk);
    }

    public static UUID decodeReject(byte[] data) throws ProtocolException {
        if (data.length != 16) {
            throw new ProtocolException("Invalid FILE_REJECT length: " + data.length);
        }
        return getUuid(ByteBuffer.wrap(data));
    }

    public static FileChunk decodeChunk(byte[] data) throws ProtocolException {
        if (data.length < 20) {
            throw new ProtocolException("Truncated FILE_CHUNK payload: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID transferId = getUuid(buf);
        int chunkIndex = buf.getInt();
        byte[] chunkData = Arrays.copyOfRange(data, 20, data.length);
        return new FileChunk(transferId, chunkIndex, chunkData);
    }

    public static FileComplete decodeComplete(byte[] data) throws ProtocolException {
        if (data.length != 16 + SHA256_BYTES) {
            throw new ProtocolException("Invalid FILE_COMPLETE length: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID transferId = getUuid(buf);
        byte[] digest = new byte[SHA256_BYTES];
        buf.get(digest);
        return new FileComplete(transferId, digest);
    }

    public static FileVerifyResult decodeVerifyResult(byte[] data) throws ProtocolException {
        if (data.length != 17) {
            throw new ProtocolException("Invalid FILE_VERIFY_RESULT length: " + data.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data);
        UUID transferId = getUuid(buf);
        byte status = buf.get();
        return new FileVerifyResult(transferId, status == 0x00);
    }

    /**
     * Strips directory segments and illegal filesystem characters to prevent path traversal.
     */
    public static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "received_file";
        }
        String base = rawName.replace('\\', '/');
        int lastSlash = base.lastIndexOf('/');
        if (lastSlash >= 0) {
            base = base.substring(lastSlash + 1);
        }
        base = base.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1F]", "_").trim();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) {
            return "received_file";
        }
        return base;
    }

    private static void putUuid(ByteBuffer buf, UUID id) {
        buf.putLong(id.getMostSignificantBits());
        buf.putLong(id.getLeastSignificantBits());
    }

    private static UUID getUuid(ByteBuffer buf) {
        return new UUID(buf.getLong(), buf.getLong());
    }
}
