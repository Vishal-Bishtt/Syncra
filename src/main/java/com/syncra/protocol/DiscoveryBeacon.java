package com.syncra.protocol;

import com.syncra.config.NetworkConfig;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Binary UDP discovery beacon broadcast on {@code UDP 45454} for zero-config LAN peer discovery.
 */
public record DiscoveryBeacon(
        byte version,
        BeaconType beaconType,
        int tcpPort,
        UUID peerId,
        String displayName
) {
    /**
     * Fixed header size: 4B Magic + 1B Version + 1B Type + 2B TcpPort + 16B UUID + 1B NameLen.
     */
    public static final int HEADER_SIZE = 25;

    public enum BeaconType {
        HELLO((byte) 0x01),
        BYE((byte) 0x02);

        private final byte code;

        BeaconType(byte code) {
            this.code = code;
        }

        public byte code() {
            return code;
        }

        public static BeaconType fromCode(byte code) throws ProtocolException {
            for (BeaconType type : values()) {
                if (type.code == code) {
                    return type;
                }
            }
            throw new ProtocolException(String.format("Unknown beacon type: 0x%02X", code));
        }
    }

    public DiscoveryBeacon {
        Objects.requireNonNull(beaconType, "beaconType must not be null");
        Objects.requireNonNull(peerId, "peerId must not be null");
        if (tcpPort < 1 || tcpPort > 65_535) {
            throw new IllegalArgumentException("tcpPort must be between 1 and 65535, got: " + tcpPort);
        }
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
        displayName = displayName.trim();
        int nameBytes = displayName.getBytes(StandardCharsets.UTF_8).length;
        if (nameBytes < 1 || nameBytes > NetworkConfig.MAX_DISPLAY_NAME_BYTES) {
            throw new IllegalArgumentException(
                    "displayName UTF-8 length must be 1.." + NetworkConfig.MAX_DISPLAY_NAME_BYTES);
        }
    }

    public static DiscoveryBeacon hello(int tcpPort, UUID peerId, String displayName) {
        return new DiscoveryBeacon(
                NetworkConfig.PROTOCOL_VERSION, BeaconType.HELLO, tcpPort, peerId, displayName);
    }

    public static DiscoveryBeacon bye(int tcpPort, UUID peerId, String displayName) {
        return new DiscoveryBeacon(
                NetworkConfig.PROTOCOL_VERSION, BeaconType.BYE, tcpPort, peerId, displayName);
    }

    /**
     * Serializes this beacon into big-endian wire bytes.
     */
    public byte[] encode() {
        byte[] nameBytes = displayName.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(HEADER_SIZE + nameBytes.length);
        buf.putInt(NetworkConfig.UDP_MAGIC);
        buf.put(version);
        buf.put(beaconType.code());
        buf.putShort((short) tcpPort);
        buf.putLong(peerId.getMostSignificantBits());
        buf.putLong(peerId.getLeastSignificantBits());
        buf.put((byte) nameBytes.length);
        buf.put(nameBytes);
        return buf.array();
    }

    public static DiscoveryBeacon decode(byte[] data) throws ProtocolException {
        Objects.requireNonNull(data, "data must not be null");
        return decode(data, 0, data.length);
    }

    /**
     * Decodes a {@link DiscoveryBeacon} from a datagram buffer slice.
     */
    public static DiscoveryBeacon decode(byte[] data, int offset, int length) throws ProtocolException {
        Objects.requireNonNull(data, "data must not be null");
        if (offset < 0 || length < 0 || offset + length > data.length) {
            throw new ProtocolException("Invalid buffer slice: offset=" + offset + ", length=" + length);
        }
        if (length < HEADER_SIZE) {
            throw new ProtocolException("Truncated discovery beacon: length=" + length);
        }

        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        int magic = buf.getInt();
        if (magic != NetworkConfig.UDP_MAGIC) {
            throw new ProtocolException(String.format("Invalid UDP beacon magic: 0x%08X", magic));
        }

        byte version = buf.get();
        if (version != NetworkConfig.PROTOCOL_VERSION) {
            throw new ProtocolException(String.format("Unsupported beacon version: 0x%02X", version));
        }

        BeaconType beaconType = BeaconType.fromCode(buf.get());
        int tcpPort = Short.toUnsignedInt(buf.getShort());
        if (tcpPort < 1) {
            throw new ProtocolException("Invalid TCP port in beacon: " + tcpPort);
        }

        long msb = buf.getLong();
        long lsb = buf.getLong();
        UUID peerId = new UUID(msb, lsb);

        int nameLen = Byte.toUnsignedInt(buf.get());
        if (nameLen < 1 || nameLen > NetworkConfig.MAX_DISPLAY_NAME_BYTES) {
            throw new ProtocolException("Invalid display name length in beacon: " + nameLen);
        }
        if (length < HEADER_SIZE + nameLen) {
            throw new ProtocolException("Truncated beacon display name: expected "
                    + (HEADER_SIZE + nameLen) + " bytes, got " + length);
        }

        byte[] nameBytes = new byte[nameLen];
        buf.get(nameBytes);
        String displayName = new String(nameBytes, StandardCharsets.UTF_8);
        if (displayName.isBlank()) {
            throw new ProtocolException("Blank display name in beacon");
        }

        return new DiscoveryBeacon(version, beaconType, tcpPort, peerId, displayName);
    }
}
