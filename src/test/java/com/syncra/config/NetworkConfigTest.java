package com.syncra.config;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NetworkConfigTest {

    @Test
    void defaultsUseExpectedConstantsAndValidValues() {
        NetworkConfig config = NetworkConfig.defaults();

        assertNotNull(config.localPeerId());
        assertFalse(config.displayName().isBlank());
        assertEquals(NetworkConfig.DEFAULT_DISCOVERY_PORT, config.discoveryPort());
        assertEquals(NetworkConfig.DEFAULT_TCP_PORT, config.tcpPort());
        assertNotNull(config.downloadDirectory());
    }

    @Test
    void fromArgsParsesAllSupportedFlags() {
        NetworkConfig config = NetworkConfig.fromArgs(new String[]{
                "--port", "46000",
                "--discovery-port", "46001",
                "--name", "Alice",
                "--download-dir", "D:/TempSyncra"
        });

        assertEquals(46000, config.tcpPort());
        assertEquals(46001, config.discoveryPort());
        assertEquals("Alice", config.displayName());
        assertEquals(Path.of("D:/TempSyncra"), config.downloadDirectory());
    }

    @Test
    void fromArgsRejectsInvalidPortsAndUnknownFlags() {
        assertThrows(IllegalArgumentException.class,
                () -> NetworkConfig.fromArgs(new String[]{"--port", "0"}));
        assertThrows(IllegalArgumentException.class,
                () -> NetworkConfig.fromArgs(new String[]{"--port", "70000"}));
        assertThrows(IllegalArgumentException.class,
                () -> NetworkConfig.fromArgs(new String[]{"--port", "abc"}));
        assertThrows(IllegalArgumentException.class,
                () -> NetworkConfig.fromArgs(new String[]{"--port"}));
        assertThrows(IllegalArgumentException.class,
                () -> NetworkConfig.fromArgs(new String[]{"--unknown", "value"}));
    }

    @Test
    void rejectsBlankOrOversizedDisplayName() {
        UUID id = UUID.randomUUID();
        Path dir = Path.of(".");

        assertThrows(IllegalArgumentException.class,
                () -> new NetworkConfig(id, "   ", 45454, 45455, dir));

        String over64Bytes = "A".repeat(65);
        assertThrows(IllegalArgumentException.class,
                () -> new NetworkConfig(id, over64Bytes, 45454, 45455, dir));

        String exactly64Bytes = "A".repeat(64);
        NetworkConfig valid = new NetworkConfig(id, "  " + exactly64Bytes + "  ", 45454, 45455, dir);
        assertEquals(exactly64Bytes, valid.displayName());
    }
}
