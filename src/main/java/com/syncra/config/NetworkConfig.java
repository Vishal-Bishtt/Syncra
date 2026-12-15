package com.syncra.config;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable runtime configuration and protocol constants for Syncra.
 */
public record NetworkConfig(
        UUID localPeerId,
        String displayName,
        int discoveryPort,
        int tcpPort,
        Path downloadDirectory
) {
    public static final int DEFAULT_DISCOVERY_PORT = 45454;
    public static final int DEFAULT_TCP_PORT = 45455;
    public static final byte PROTOCOL_VERSION = (byte) 0x01;
    public static final int UDP_MAGIC = 0x53594E43; // "SYNC"
    public static final short TCP_MAGIC = (short) 0x5359; // "SY"
    public static final long HEARTBEAT_INTERVAL_MS = 3_000L;
    public static final long PEER_TIMEOUT_MS = 10_000L;
    public static final int CHUNK_SIZE_BYTES = 65_536; // 64 KB
    public static final int MAX_FRAME_PAYLOAD_BYTES = 131_072; // 128 KB
    public static final int OUTBOUND_QUEUE_CAPACITY = 64;
    public static final long UI_PROGRESS_THROTTLE_MS = 75L;
    public static final int MAX_DISPLAY_NAME_BYTES = 64;

    public NetworkConfig {
        Objects.requireNonNull(localPeerId, "localPeerId must not be null");
        Objects.requireNonNull(downloadDirectory, "downloadDirectory must not be null");
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
        displayName = displayName.trim();
        byte[] nameBytes = displayName.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length > MAX_DISPLAY_NAME_BYTES) {
            throw new IllegalArgumentException(
                    "displayName UTF-8 byte length must be <= " + MAX_DISPLAY_NAME_BYTES);
        }
        validatePort("discoveryPort", discoveryPort);
        validatePort("tcpPort", tcpPort);
    }

    private static void validatePort(String field, int port) {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException(field + " must be between 1 and 65535, got: " + port);
        }
    }

    /**
     * Creates a configuration using default ports, OS username, and ~/Downloads/Syncra.
     */
    public static NetworkConfig defaults() {
        String rawUser = System.getProperty("user.name", "SyncraUser");
        if (rawUser == null || rawUser.isBlank()) {
            rawUser = "SyncraUser";
        }
        String safeName = truncateUtf8(rawUser.trim(), MAX_DISPLAY_NAME_BYTES);
        Path defaultDownloadDir = Path.of(System.getProperty("user.home", "."), "Downloads", "Syncra");
        return new NetworkConfig(
                UUID.randomUUID(),
                safeName,
                DEFAULT_DISCOVERY_PORT,
                DEFAULT_TCP_PORT,
                defaultDownloadDir
        );
    }

    /**
     * Builds a configuration from CLI arguments:
     * {@code --port <n>}, {@code --discovery-port <n>}, {@code --name <str>}, {@code --download-dir <path>}.
     */
    public static NetworkConfig fromArgs(String[] args) {
        NetworkConfig base = defaults();
        if (args == null || args.length == 0) {
            return base;
        }

        int tcpPort = base.tcpPort();
        int discoveryPort = base.discoveryPort();
        String name = base.displayName();
        Path downloadDir = base.downloadDirectory();

        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            if (flag == null) {
                throw new IllegalArgumentException("Null argument at index " + i);
            }
            String value = requireValue(args, i, flag);
            i++;
            switch (flag) {
                case "--port" -> tcpPort = parsePort(flag, value);
                case "--discovery-port" -> discoveryPort = parsePort(flag, value);
                case "--name" -> name = value;
                case "--download-dir" -> {
                    if (value.isBlank()) {
                        throw new IllegalArgumentException("--download-dir must not be blank");
                    }
                    downloadDir = Path.of(value);
                }
                default -> throw new IllegalArgumentException("Unknown argument: " + flag);
            }
        }

        return new NetworkConfig(base.localPeerId(), name, discoveryPort, tcpPort, downloadDir);
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (!flag.startsWith("--")) {
            throw new IllegalArgumentException("Unknown argument: " + flag);
        }
        if (index + 1 >= args.length || args[index + 1] == null) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index + 1];
    }

    private static int parsePort(String flag, String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + flag + ": " + value, ex);
        }
    }

    /**
     * Truncates a string on whole-character boundaries so its UTF-8 encoding does not exceed maxBytes.
     */
    private static String truncateUtf8(String input, int maxBytes) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return input;
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < input.length(); ) {
            int cp = input.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int len = ch.getBytes(StandardCharsets.UTF_8).length;
            if (used + len > maxBytes) {
                break;
            }
            sb.append(ch);
            used += len;
            i += Character.charCount(cp);
        }
        return sb.isEmpty() ? "SyncraUser" : sb.toString();
    }
}
