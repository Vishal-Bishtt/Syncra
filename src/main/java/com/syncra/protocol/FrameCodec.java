package com.syncra.protocol;

import com.syncra.config.NetworkConfig;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Stateless binary encoder and decoder for {@link Frame} over raw TCP byte streams.
 */
public final class FrameCodec {

    private FrameCodec() {
    }

    /**
     * Writes a complete {@link Frame} (16-byte header + payload) and flushes the stream.
     */
    public static void encode(Frame frame, OutputStream out) throws IOException {
        Objects.requireNonNull(frame, "frame must not be null");
        Objects.requireNonNull(out, "out must not be null");

        byte[] header = frame.encodeHeader();
        out.write(header);
        byte[] payload = frame.payload();
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    /**
     * Serializes a {@link Frame} into a single byte array ({@code header || payload}).
     */
    public static byte[] encodeToBytes(Frame frame) {
        Objects.requireNonNull(frame, "frame must not be null");
        byte[] header = frame.encodeHeader();
        byte[] payload = frame.payload();
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Frame.HEADER_SIZE + payload.length);
        baos.writeBytes(header);
        baos.writeBytes(payload);
        return baos.toByteArray();
    }

    /**
     * Reads and validates a single {@link Frame} from {@code in} using {@code readFully()}
     * so TCP packet fragmentation and coalescing are handled deterministically.
     *
     * @throws java.io.EOFException if the stream ends cleanly before the next frame header
     * @throws ProtocolException    if magic, version, opcode, or payload length is invalid
     */
    public static Frame decode(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in must not be null");
        DataInputStream dis = (in instanceof DataInputStream d) ? d : new DataInputStream(in);

        byte[] header = new byte[Frame.HEADER_SIZE];
        dis.readFully(header);

        ByteBuffer buf = ByteBuffer.wrap(header);
        short magic = buf.getShort();
        if (magic != NetworkConfig.TCP_MAGIC) {
            throw new ProtocolException(String.format("Invalid TCP frame magic: 0x%04X", magic));
        }

        byte version = buf.get();
        if (version != NetworkConfig.PROTOCOL_VERSION) {
            throw new ProtocolException(String.format("Unsupported protocol version: 0x%02X", version));
        }

        byte typeCode = buf.get();
        PacketType type = PacketType.fromCode(typeCode);

        byte flags = buf.get();
        // Skip 3 reserved bytes
        buf.get();
        buf.get();
        buf.get();

        int sequenceNo = buf.getInt();
        int payloadLength = buf.getInt();
        if (payloadLength < 0 || payloadLength > NetworkConfig.MAX_FRAME_PAYLOAD_BYTES) {
            throw new ProtocolException(
                    "Invalid frame payload length: " + payloadLength
                            + " (max " + NetworkConfig.MAX_FRAME_PAYLOAD_BYTES + ")");
        }

        byte[] payload = new byte[payloadLength];
        if (payloadLength > 0) {
            dis.readFully(payload);
        }

        return new Frame(version, type, flags, sequenceNo, payload);
    }
}
