package com.syncra.protocol;

import com.syncra.config.NetworkConfig;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DiscoveryBeaconTest {

    @Test
    void roundTripHelloAndByeIncludingUnsignedHighPort() throws ProtocolException {
        UUID peerId = UUID.randomUUID();
        DiscoveryBeacon hello = DiscoveryBeacon.hello(45455, peerId, "Alice");
        byte[] encodedHello = hello.encode();

        assertEquals((byte) 'S', encodedHello[0]);
        assertEquals((byte) 'Y', encodedHello[1]);
        assertEquals((byte) 'N', encodedHello[2]);
        assertEquals((byte) 'C', encodedHello[3]);

        DiscoveryBeacon decodedHello = DiscoveryBeacon.decode(encodedHello);
        assertEquals(hello, decodedHello);

        DiscoveryBeacon byeMaxPort = DiscoveryBeacon.bye(65_535, peerId, "Bob");
        DiscoveryBeacon decodedBye = DiscoveryBeacon.decode(byeMaxPort.encode());
        assertEquals(byeMaxPort, decodedBye);
        assertEquals(65_535, decodedBye.tcpPort());
    }

    @Test
    void supportsUtf8DisplayNamesAndNonZeroBufferOffset() throws ProtocolException {
        UUID peerId = UUID.randomUUID();
        String name = "Aarav 🚀";
        DiscoveryBeacon original = DiscoveryBeacon.hello(45455, peerId, name);
        byte[] encoded = original.encode();

        byte[] datagramBuffer = new byte[1024];
        int offset = 128;
        System.arraycopy(encoded, 0, datagramBuffer, offset, encoded.length);

        DiscoveryBeacon decoded = DiscoveryBeacon.decode(datagramBuffer, offset, encoded.length);
        assertEquals(original, decoded);
        assertEquals(name, decoded.displayName());
    }

    @Test
    void rejectsMalformedOrTruncatedBeacons() {
        UUID peerId = UUID.randomUUID();
        byte[] valid = DiscoveryBeacon.hello(45455, peerId, "Alice").encode();

        byte[] badMagic = valid.clone();
        badMagic[0] = 0x00;
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 0x09;
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(badVersion));

        byte[] badType = valid.clone();
        badType[5] = 0x55;
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(badType));

        byte[] truncated = new byte[DiscoveryBeacon.HEADER_SIZE - 1];
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(truncated));

        byte[] zeroNameLen = valid.clone();
        zeroNameLen[24] = 0;
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(zeroNameLen));

        byte[] oversizedNameLen = valid.clone();
        oversizedNameLen[24] = (byte) (NetworkConfig.MAX_DISPLAY_NAME_BYTES + 1);
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(oversizedNameLen));

        byte[] truncatedName = ByteBuffer.allocate(DiscoveryBeacon.HEADER_SIZE + 2).put(valid, 0, DiscoveryBeacon.HEADER_SIZE + 2).array();
        assertThrows(ProtocolException.class, () -> DiscoveryBeacon.decode(truncatedName));
    }
}
