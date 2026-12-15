package com.syncra.crypto;

import com.syncra.config.NetworkConfig;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Cryptographic hashing and constant-time comparison utilities using SHA-256.
 */
public final class IntegrityUtil {

    private static final HexFormat LOWER_HEX = HexFormat.of();
    private static final HexFormat UPPER_SPACED_HEX = HexFormat.ofDelimiter(" ").withUpperCase();

    private IntegrityUtil() {
    }

    /**
     * Returns a fresh {@code SHA-256} {@link MessageDigest} instance.
     */
    public static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable in JVM", ex);
        }
    }

    /**
     * Computes the SHA-256 digest of an in-memory byte array.
     */
    public static byte[] sha256(byte[] data) {
        Objects.requireNonNull(data, "data must not be null");
        return newSha256().digest(data);
    }

    /**
     * Streams a file in {@link NetworkConfig#CHUNK_SIZE_BYTES} (64 KB) blocks and computes its SHA-256 digest.
     */
    public static byte[] sha256(Path file) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        MessageDigest md = newSha256();
        byte[] buffer = new byte[NetworkConfig.CHUNK_SIZE_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                md.update(buffer, 0, read);
            }
        }
        return md.digest();
    }

    /**
     * Constant-time digest comparison to prevent timing side-channels.
     */
    public static boolean constantTimeEquals(byte[] expected, byte[] actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected, actual);
    }

    /**
     * Formats bytes as lowercase hexadecimal.
     */
    public static String toHex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes must not be null");
        return LOWER_HEX.formatHex(bytes);
    }

    /**
     * Formats up to {@code maxBytes} as uppercase space-separated hex for packet inspection previews.
     */
    public static String toHexPreview(byte[] bytes, int maxBytes) {
        Objects.requireNonNull(bytes, "bytes must not be null");
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be >= 0");
        }
        if (bytes.length == 0 || maxBytes == 0) {
            return "";
        }
        int limit = Math.min(bytes.length, maxBytes);
        String preview = UPPER_SPACED_HEX.formatHex(bytes, 0, limit);
        return bytes.length > maxBytes ? preview + " ..." : preview;
    }
}
