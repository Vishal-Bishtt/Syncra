package com.syncra.protocol;

import com.syncra.config.NetworkConfig;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable TCP application-layer frame with a fixed 16-byte big-endian header
 * and a length-prefixed payload (capped at {@link NetworkConfig#MAX_FRAME_PAYLOAD_BYTES}).
 */
public record Frame(
        byte version,
        PacketType type,
        byte flags,
        int sequenceNo,
        byte[] payload
) {
    public static final int HEADER_SIZE = 16;
    public static final byte FLAG_NONE = (byte) 0x00;
    public static final byte FLAG_ENCRYPTED = (byte) 0x01;

    public Frame {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(payload, "payload must not be null");
        if (payload.length > NetworkConfig.MAX_FRAME_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "Payload length " + payload.length + " exceeds max " + NetworkConfig.MAX_FRAME_PAYLOAD_BYTES);
        }
        payload = payload.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    public int payloadLength() {
        return payload.length;
    }

    public boolean isEncrypted() {
        return (flags & FLAG_ENCRYPTED) != 0;
    }

    /**
     * Builds the exact 16-byte big-endian wire header (also used as AES-GCM AAD).
     */
    public static byte[] buildHeader(
            byte version,
            PacketType type,
            byte flags,
            int sequenceNo,
            int payloadLength
    ) {
        Objects.requireNonNull(type, "type must not be null");
        if (payloadLength < 0 || payloadLength > NetworkConfig.MAX_FRAME_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Invalid payloadLength: " + payloadLength);
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_SIZE);
        buf.putShort(NetworkConfig.TCP_MAGIC);
        buf.put(version);
        buf.put(type.code());
        buf.put(flags);
        buf.put((byte) 0x00);
        buf.put((byte) 0x00);
        buf.put((byte) 0x00);
        buf.putInt(sequenceNo);
        buf.putInt(payloadLength);
        return buf.array();
    }

    /**
     * Encodes this frame's 16-byte header in network byte order (big-endian).
     */
    public byte[] encodeHeader() {
        return buildHeader(version, type, flags, sequenceNo, payload.length);
    }

    public static Frame plaintext(PacketType type, int sequenceNo, byte[] payload) {
        return new Frame(NetworkConfig.PROTOCOL_VERSION, type, FLAG_NONE, sequenceNo, payload);
    }

    public static Frame encrypted(PacketType type, int sequenceNo, byte[] ciphertextPayload) {
        return new Frame(NetworkConfig.PROTOCOL_VERSION, type, FLAG_ENCRYPTED, sequenceNo, ciphertextPayload);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Frame other)) return false;
        return version == other.version
                && flags == other.flags
                && sequenceNo == other.sequenceNo
                && type == other.type
                && Arrays.equals(payload, other.payload);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(version, type, flags, sequenceNo);
        result = 31 * result + Arrays.hashCode(payload);
        return result;
    }

    @Override
    public String toString() {
        return "Frame[version=" + version
                + ", type=" + type
                + ", flags=" + String.format("0x%02X", flags)
                + ", sequenceNo=" + sequenceNo
                + ", payloadLength=" + payload.length + "]";
    }
}
