package com.syncra.protocol;

import com.syncra.config.NetworkConfig;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrameCodecTest {

    @Test
    void roundTripPlaintextAndEncryptedFramesWithExactWireHeader() throws IOException {
        byte[] msg = "Hello Syncra".getBytes(StandardCharsets.UTF_8);
        Frame original = Frame.encrypted(PacketType.CHAT_TEXT, 42, msg);

        byte[] wire = FrameCodec.encodeToBytes(original);
        assertEquals(Frame.HEADER_SIZE + msg.length, wire.length);

        // Verify exact 16-byte big-endian header bytes
        assertEquals((byte) 0x53, wire[0]); // 'S'
        assertEquals((byte) 0x59, wire[1]); // 'Y'
        assertEquals(NetworkConfig.PROTOCOL_VERSION, wire[2]);
        assertEquals(PacketType.CHAT_TEXT.code(), wire[3]);
        assertEquals(Frame.FLAG_ENCRYPTED, wire[4]);
        assertEquals(42, ByteBuffer.wrap(wire, 8, 4).getInt());
        assertEquals(msg.length, ByteBuffer.wrap(wire, 12, 4).getInt());

        Frame decoded = FrameCodec.decode(new ByteArrayInputStream(wire));
        assertEquals(original, decoded);
        assertTrue(decoded.isEncrypted());
        assertArrayEquals(msg, decoded.payload());
    }

    @Test
    void roundTripEmptyAndMaxSizePayloads() throws IOException {
        Frame ping = Frame.plaintext(PacketType.PING, 0, new byte[0]);
        Frame decodedPing = FrameCodec.decode(new ByteArrayInputStream(FrameCodec.encodeToBytes(ping)));
        assertEquals(ping, decodedPing);
        assertEquals(0, decodedPing.payloadLength());

        byte[] maxPayload = new byte[NetworkConfig.MAX_FRAME_PAYLOAD_BYTES];
        for (int i = 0; i < maxPayload.length; i++) {
            maxPayload[i] = (byte) (i & 0xFF);
        }
        Frame maxFrame = Frame.encrypted(PacketType.FILE_CHUNK, 99, maxPayload);
        Frame decodedMax = FrameCodec.decode(new ByteArrayInputStream(FrameCodec.encodeToBytes(maxFrame)));
        assertEquals(maxFrame, decodedMax);
    }

    @Test
    void handlesTcpFragmentationOneByteAtATime() throws IOException {
        byte[] payload = new byte[4096];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 31) & 0xFF);
        }
        Frame original = Frame.encrypted(PacketType.FILE_CHUNK, 7, payload);
        byte[] wire = FrameCodec.encodeToBytes(original);

        InputStream oneByteStream = new InputStream() {
            private int pos = 0;

            @Override
            public int read() {
                return pos < wire.length ? (wire[pos++] & 0xFF) : -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (pos >= wire.length) return -1;
                b[off] = wire[pos++];
                return 1; // Force single-byte fragmentation
            }
        };

        Frame decoded = FrameCodec.decode(oneByteStream);
        assertEquals(original, decoded);
    }

    @Test
    void handlesTcpCoalescingMultipleFramesInSingleStream() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Frame> sent = List.of(
                Frame.plaintext(PacketType.HANDSHAKE_INIT, 1, new byte[]{1, 2, 3}),
                Frame.plaintext(PacketType.HANDSHAKE_ACK, 2, new byte[]{4, 5, 6, 7}),
                Frame.encrypted(PacketType.CHAT_TEXT, 3, "First".getBytes(StandardCharsets.UTF_8)),
                Frame.encrypted(PacketType.CHAT_TEXT, 4, "Second".getBytes(StandardCharsets.UTF_8)),
                Frame.encrypted(PacketType.PONG, 5, new byte[0])
        );
        for (Frame f : sent) {
            FrameCodec.encode(f, out);
        }

        ByteArrayInputStream in = new ByteArrayInputStream(out.toByteArray());
        List<Frame> received = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            received.add(FrameCodec.decode(in));
        }

        assertEquals(sent, received);
        assertThrows(EOFException.class, () -> FrameCodec.decode(in));
    }

    @Test
    void rejectsInvalidMagicVersionOpcodeAndOversizedLength() {
        byte[] badMagic = Frame.buildHeader(NetworkConfig.PROTOCOL_VERSION, PacketType.PING, Frame.FLAG_NONE, 0, 0);
        badMagic[0] = 0x00;
        assertThrows(ProtocolException.class, () -> FrameCodec.decode(new ByteArrayInputStream(badMagic)));

        byte[] badVersion = Frame.buildHeader((byte) 0x02, PacketType.PING, Frame.FLAG_NONE, 0, 0);
        assertThrows(ProtocolException.class, () -> FrameCodec.decode(new ByteArrayInputStream(badVersion)));

        byte[] badOpcode = Frame.buildHeader(NetworkConfig.PROTOCOL_VERSION, PacketType.PING, Frame.FLAG_NONE, 0, 0);
        badOpcode[3] = (byte) 0x7F;
        assertThrows(ProtocolException.class, () -> FrameCodec.decode(new ByteArrayInputStream(badOpcode)));

        byte[] oversized = Frame.buildHeader(NetworkConfig.PROTOCOL_VERSION, PacketType.PING, Frame.FLAG_NONE, 0, 0);
        ByteBuffer.wrap(oversized).putInt(12, NetworkConfig.MAX_FRAME_PAYLOAD_BYTES + 1);
        assertThrows(ProtocolException.class, () -> FrameCodec.decode(new ByteArrayInputStream(oversized)));

        byte[] negativeLen = Frame.buildHeader(NetworkConfig.PROTOCOL_VERSION, PacketType.PING, Frame.FLAG_NONE, 0, 0);
        ByteBuffer.wrap(negativeLen).putInt(12, -5);
        assertThrows(ProtocolException.class, () -> FrameCodec.decode(new ByteArrayInputStream(negativeLen)));
    }
}
