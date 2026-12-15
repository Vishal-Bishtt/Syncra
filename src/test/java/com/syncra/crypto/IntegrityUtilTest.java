package com.syncra.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.*;

class IntegrityUtilTest {

    @Test
    void matchesNistSha256TestVectors() {
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                IntegrityUtil.toHex(IntegrityUtil.sha256(new byte[0]))
        );
        assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                IntegrityUtil.toHex(IntegrityUtil.sha256("abc".getBytes(StandardCharsets.UTF_8)))
        );
    }

    @Test
    void streamingFileSha256MatchesInMemoryAndIncrementalDigest(@TempDir Path tempDir) throws IOException {
        byte[] data = new byte[200_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) ((i * 17 + 3) & 0xFF);
        }
        Path file = tempDir.resolve("sample.bin");
        Files.write(file, data);

        byte[] expected = IntegrityUtil.sha256(data);
        byte[] actual = IntegrityUtil.sha256(file);
        assertTrue(IntegrityUtil.constantTimeEquals(expected, actual));

        MessageDigest incremental = IntegrityUtil.newSha256();
        incremental.update(data, 0, 65_536);
        incremental.update(data, 65_536, data.length - 65_536);
        assertTrue(IntegrityUtil.constantTimeEquals(expected, incremental.digest()));
    }

    @Test
    void constantTimeEqualsAndHexPreviewBehaveCorrectly() {
        byte[] a = new byte[]{0x0A, (byte) 0xFF, 0x10, 0x20};
        byte[] b = new byte[]{0x0A, (byte) 0xFF, 0x10, 0x20};
        byte[] c = new byte[]{0x0A, (byte) 0xFF, 0x10, 0x21};

        assertTrue(IntegrityUtil.constantTimeEquals(a, b));
        assertFalse(IntegrityUtil.constantTimeEquals(a, c));
        assertFalse(IntegrityUtil.constantTimeEquals(a, null));

        assertEquals("0A FF ...", IntegrityUtil.toHexPreview(a, 2));
        assertEquals("0A FF 10 20", IntegrityUtil.toHexPreview(a, 8));
        assertEquals("", IntegrityUtil.toHexPreview(new byte[0], 4));
    }
}
