package com.syncra.crypto;

import com.syncra.config.NetworkConfig;
import com.syncra.protocol.Frame;
import com.syncra.protocol.PacketType;
import org.junit.jupiter.api.Test;

import javax.crypto.AEADBadTagException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class SessionCipherTest {

    private static SessionCipher[] createPairedCiphers() throws GeneralSecurityException {
        KeyPair alice = KeyExchangeManager.generateEphemeralKeyPair();
        KeyPair bob = KeyExchangeManager.generateEphemeralKeyPair();
        var aliceKeys = KeyExchangeManager.deriveSessionKeys(
                alice.getPrivate(), alice.getPublic(), bob.getPublic(), true);
        var bobKeys = KeyExchangeManager.deriveSessionKeys(
                bob.getPrivate(), bob.getPublic(), alice.getPublic(), false);
        return new SessionCipher[]{new SessionCipher(aliceKeys), new SessionCipher(bobKeys)};
    }

    @Test
    void bidirectionalFrameEncryptionAndDecryptionRoundTrip() throws GeneralSecurityException {
        SessionCipher[] pair = createPairedCiphers();
        SessionCipher aliceCipher = pair[0];
        SessionCipher bobCipher = pair[1];

        byte[] msgA2B = "Secret message from Alice".getBytes(StandardCharsets.UTF_8);
        Frame frameA2B = aliceCipher.encryptFrame(PacketType.CHAT_TEXT, 1, msgA2B);
        assertTrue(frameA2B.isEncrypted());
        assertEquals(msgA2B.length + SessionCipher.CIPHERTEXT_OVERHEAD, frameA2B.payloadLength());
        assertArrayEquals(msgA2B, bobCipher.decryptFrame(frameA2B));

        byte[] msgB2A = "Reply from Bob".getBytes(StandardCharsets.UTF_8);
        Frame frameB2A = bobCipher.encryptFrame(PacketType.CHAT_TEXT, 1, msgB2A);
        assertArrayEquals(msgB2A, aliceCipher.decryptFrame(frameB2A));
    }

    @Test
    void detectsCiphertextTamperingWithAeadBadTagException() throws GeneralSecurityException {
        SessionCipher[] pair = createPairedCiphers();
        SessionCipher aliceCipher = pair[0];
        SessionCipher bobCipher = pair[1];

        Frame encrypted = aliceCipher.encryptFrame(
                PacketType.CHAT_TEXT, 5, "Do not alter me".getBytes(StandardCharsets.UTF_8));
        byte[] tamperedPayload = encrypted.payload();
        tamperedPayload[SessionCipher.IV_LENGTH_BYTES + 2] ^= (byte) 0x01;

        Frame tamperedFrame = Frame.encrypted(PacketType.CHAT_TEXT, 5, tamperedPayload);
        assertThrows(AEADBadTagException.class, () -> bobCipher.decryptFrame(tamperedFrame));
    }

    @Test
    void detectsHeaderAadTamperingOnSequenceNoAndPacketType() throws GeneralSecurityException {
        SessionCipher[] pair = createPairedCiphers();
        SessionCipher aliceCipher = pair[0];
        SessionCipher bobCipher = pair[1];

        Frame encrypted = aliceCipher.encryptFrame(
                PacketType.CHAT_TEXT, 10, "Header-bound payload".getBytes(StandardCharsets.UTF_8));

        // Attacker alters sequenceNo in header without touching payload
        Frame alteredSeq = new Frame(
                NetworkConfig.PROTOCOL_VERSION,
                PacketType.CHAT_TEXT,
                Frame.FLAG_ENCRYPTED,
                11,
                encrypted.payload()
        );
        assertThrows(AEADBadTagException.class, () -> bobCipher.decryptFrame(alteredSeq));

        // Attacker alters PacketType in header without touching payload
        Frame alteredType = new Frame(
                NetworkConfig.PROTOCOL_VERSION,
                PacketType.FILE_COMPLETE,
                Frame.FLAG_ENCRYPTED,
                10,
                encrypted.payload()
        );
        assertThrows(AEADBadTagException.class, () -> bobCipher.decryptFrame(alteredType));
    }

    @Test
    void wrongDirectionalKeyFailsDecryption() throws GeneralSecurityException {
        SessionCipher[] pair = createPairedCiphers();
        SessionCipher aliceCipher = pair[0];

        Frame selfSent = aliceCipher.encryptFrame(
                PacketType.CHAT_TEXT, 1, "Loopback".getBytes(StandardCharsets.UTF_8));
        // Alice trying to decrypt her own outbound frame using her receiveKey must fail
        assertThrows(AEADBadTagException.class, () -> aliceCipher.decryptFrame(selfSent));
    }

    @Test
    void identicalPlaintextProducesUniqueIvAndCiphertextPerEncryption() throws GeneralSecurityException {
        SessionCipher[] pair = createPairedCiphers();
        SessionCipher aliceCipher = pair[0];
        SessionCipher bobCipher = pair[1];

        byte[] plain = "Same message".getBytes(StandardCharsets.UTF_8);
        byte[] aad = "aad".getBytes(StandardCharsets.UTF_8);

        byte[] c1 = aliceCipher.encrypt(plain, aad);
        byte[] c2 = aliceCipher.encrypt(plain, aad);

        assertFalse(Arrays.equals(c1, c2));
        assertFalse(Arrays.equals(
                Arrays.copyOfRange(c1, 0, SessionCipher.IV_LENGTH_BYTES),
                Arrays.copyOfRange(c2, 0, SessionCipher.IV_LENGTH_BYTES)
        ));
        assertArrayEquals(plain, bobCipher.decrypt(c1, aad));
        assertArrayEquals(plain, bobCipher.decrypt(c2, aad));
    }
}
