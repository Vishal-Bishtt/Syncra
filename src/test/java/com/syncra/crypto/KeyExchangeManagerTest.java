package com.syncra.crypto;

import org.junit.jupiter.api.Test;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class KeyExchangeManagerTest {

    @Test
    void bidirectionalX25519HandshakeDerivesMatchingDirectionalKeysAndSas() throws GeneralSecurityException {
        KeyPair alice = KeyExchangeManager.generateEphemeralKeyPair();
        KeyPair bob = KeyExchangeManager.generateEphemeralKeyPair();

        KeyExchangeManager.SessionKeys aliceKeys = KeyExchangeManager.deriveSessionKeys(
                alice.getPrivate(), alice.getPublic(), bob.getPublic(), true);
        KeyExchangeManager.SessionKeys bobKeys = KeyExchangeManager.deriveSessionKeys(
                bob.getPrivate(), bob.getPublic(), alice.getPublic(), false);

        assertArrayEquals(aliceKeys.sendKey().getEncoded(), bobKeys.receiveKey().getEncoded());
        assertArrayEquals(aliceKeys.receiveKey().getEncoded(), bobKeys.sendKey().getEncoded());
        assertFalse(java.util.Arrays.equals(
                aliceKeys.sendKey().getEncoded(), aliceKeys.receiveKey().getEncoded()));

        assertEquals(32, aliceKeys.sendKey().getEncoded().length);
        assertEquals(aliceKeys.sasFingerprint(), bobKeys.sasFingerprint());
        assertTrue(aliceKeys.sasFingerprint().matches("\\d{6}"));
    }

    @Test
    void separateEphemeralHandshakesProvideForwardSecrecy() throws GeneralSecurityException {
        KeyPair a1 = KeyExchangeManager.generateEphemeralKeyPair();
        KeyPair b1 = KeyExchangeManager.generateEphemeralKeyPair();
        KeyExchangeManager.SessionKeys session1 = KeyExchangeManager.deriveSessionKeys(
                a1.getPrivate(), a1.getPublic(), b1.getPublic(), true);

        KeyPair a2 = KeyExchangeManager.generateEphemeralKeyPair();
        KeyPair b2 = KeyExchangeManager.generateEphemeralKeyPair();
        KeyExchangeManager.SessionKeys session2 = KeyExchangeManager.deriveSessionKeys(
                a2.getPrivate(), a2.getPublic(), b2.getPublic(), true);

        assertFalse(java.util.Arrays.equals(
                session1.sendKey().getEncoded(), session2.sendKey().getEncoded()));
    }

    @Test
    void publicKeyEncodeAndDecodeRoundTrip() throws GeneralSecurityException {
        KeyPair kp = KeyExchangeManager.generateEphemeralKeyPair();
        byte[] encoded = KeyExchangeManager.encodePublicKey(kp.getPublic());
        PublicKey decoded = KeyExchangeManager.decodePublicKey(encoded);

        assertArrayEquals(kp.getPublic().getEncoded(), decoded.getEncoded());
    }

    @Test
    void hkdfSha256MatchesRfc5869TestVector1() throws GeneralSecurityException {
        HexFormat hex = HexFormat.of();
        byte[] ikm = hex.parseHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
        byte[] salt = hex.parseHex("000102030405060708090a0b0c");
        byte[] info = hex.parseHex("f0f1f2f3f4f5f6f7f8f9");

        byte[] prk = KeyExchangeManager.hkdfExtract(salt, ikm);
        byte[] okm = KeyExchangeManager.hkdfExpand(prk, info, 42);

        assertEquals(
                "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5",
                IntegrityUtil.toHex(prk)
        );
        assertEquals(
                "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                IntegrityUtil.toHex(okm)
        );
    }
}
