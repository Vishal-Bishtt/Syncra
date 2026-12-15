package com.syncra.protocol;

/**
 * Application-layer 1-byte opcodes for Syncra TCP frames.
 */
public enum PacketType {
    HANDSHAKE_INIT((byte) 0x01),
    HANDSHAKE_ACK((byte) 0x02),
    HANDSHAKE_VERIFY((byte) 0x03),
    CHAT_TEXT((byte) 0x10),
    FILE_OFFER((byte) 0x20),
    FILE_ACCEPT((byte) 0x21),
    FILE_REJECT((byte) 0x22),
    FILE_CHUNK((byte) 0x23),
    FILE_COMPLETE((byte) 0x24),
    FILE_VERIFY_RESULT((byte) 0x25),
    PING((byte) 0x30),
    PONG((byte) 0x31);

    private final byte code;

    PacketType(byte code) {
        this.code = code;
    }

    public byte code() {
        return code;
    }

    public static PacketType fromCode(byte code) throws ProtocolException {
        for (PacketType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new ProtocolException(String.format("Unknown packet type opcode: 0x%02X", code));
    }
}
