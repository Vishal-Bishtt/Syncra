package com.syncra.crypto;

import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Objects;

/**
 * Ephemeral X25519 Elliptic-Curve Diffie-Hellman (ECDH) key exchange and
 * RFC 5869 HKDF-SHA256 session key derivation.
 */
public final class KeyExchangeManager {

    private static final int HASH_LEN = 32;
    private static final int AES_KEY_BYTES = 32; // 256-bit
    private static final byte[] INFO_A2B = "syncra-a2b".getBytes(StandardCharsets.UTF_8);
    private static final byte[] INFO_B2A = "syncra-b2a".getBytes(StandardCharsets.UTF_8);
    private static final byte[] INFO_SAS = "syncra-sas".getBytes(StandardCharsets.UTF_8);

    private KeyExchangeManager() {
    }

    /**
     * Directional 256-bit AES session keys and a 6-digit Short Authentication String (SAS).
     */
    public record SessionKeys(SecretKey sendKey, SecretKey receiveKey, String sasFingerprint) {
        public SessionKeys {
            Objects.requireNonNull(sendKey, "sendKey must not be null");
            Objects.requireNonNull(receiveKey, "receiveKey must not be null");
            Objects.requireNonNull(sasFingerprint, "sasFingerprint must not be null");
        }
    }

    /**
     * Generates a fresh ephemeral X25519 key pair for a single peer connection.
     */
    public static KeyPair generateEphemeralKeyPair() throws GeneralSecurityException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("X25519");
        return kpg.generateKeyPair();
    }

    /**
     * Encodes an X25519 public key in standard X.509 DER format for wire transmission.
     */
    public static byte[] encodePublicKey(PublicKey key) {
        Objects.requireNonNull(key, "key must not be null");
        return key.getEncoded();
    }

    /**
     * Decodes an X.509 DER-encoded X25519 public key received from a peer.
     */
    public static PublicKey decodePublicKey(byte[] encoded) throws GeneralSecurityException {
        Objects.requireNonNull(encoded, "encoded must not be null");
        KeyFactory kf = KeyFactory.getInstance("X25519");
        return kf.generatePublic(new X509EncodedKeySpec(encoded));
    }

    /**
     * Executes X25519 Diffie-Hellman key agreement to produce the raw 32-byte shared secret.
     */
    public static byte[] computeSharedSecret(PrivateKey localPrivate, PublicKey remotePublic)
            throws GeneralSecurityException {
        Objects.requireNonNull(localPrivate, "localPrivate must not be null");
        Objects.requireNonNull(remotePublic, "remotePublic must not be null");
        KeyAgreement agreement = KeyAgreement.getInstance("XDH");
        agreement.init(localPrivate);
        agreement.doPhase(remotePublic, true);
        return agreement.generateSecret();
    }

    /**
     * Derives directional AES-256 keys and a 6-digit SAS fingerprint from the ephemeral
     * X25519 handshake transcript.
     */
    public static SessionKeys deriveSessionKeys(
            PrivateKey localPrivate,
            PublicKey localPublic,
            PublicKey remotePublic,
            boolean isInitiator
    ) throws GeneralSecurityException {
        Objects.requireNonNull(localPrivate, "localPrivate must not be null");
        Objects.requireNonNull(localPublic, "localPublic must not be null");
        Objects.requireNonNull(remotePublic, "remotePublic must not be null");

        byte[] localPubBytes = encodePublicKey(localPublic);
        byte[] remotePubBytes = encodePublicKey(remotePublic);
        byte[] initiatorPub = isInitiator ? localPubBytes : remotePubBytes;
        byte[] responderPub = isInitiator ? remotePubBytes : localPubBytes;

        MessageDigest sha256 = IntegrityUtil.newSha256();
        sha256.update(initiatorPub);
        sha256.update(responderPub);
        byte[] transcriptSalt = sha256.digest();

        byte[] sharedSecret = computeSharedSecret(localPrivate, remotePublic);
        byte[] prk = null;
        try {
            prk = hkdfExtract(transcriptSalt, sharedSecret);
            byte[] keyA2BBytes = hkdfExpand(prk, INFO_A2B, AES_KEY_BYTES);
            byte[] keyB2ABytes = hkdfExpand(prk, INFO_B2A, AES_KEY_BYTES);
            byte[] sasBytes = hkdfExpand(prk, INFO_SAS, 4);

            SecretKey keyA2B = new SecretKeySpec(keyA2BBytes, "AES");
            SecretKey keyB2A = new SecretKeySpec(keyB2ABytes, "AES");
            Arrays.fill(keyA2BBytes, (byte) 0);
            Arrays.fill(keyB2ABytes, (byte) 0);

            int sasInt = ByteBuffer.wrap(sasBytes).getInt() & 0x7FFF_FFFF;
            String sasFingerprint = String.format("%06d", sasInt % 1_000_000);

            return isInitiator
                    ? new SessionKeys(keyA2B, keyB2A, sasFingerprint)
                    : new SessionKeys(keyB2A, keyA2B, sasFingerprint);
        } finally {
            Arrays.fill(sharedSecret, (byte) 0);
            if (prk != null) {
                Arrays.fill(prk, (byte) 0);
            }
        }
    }

    /**
     * RFC 5869 HKDF-Extract: {@code PRK = HMAC-SHA256(salt, IKM)}.
     */
    public static byte[] hkdfExtract(byte[] salt, byte[] ikm) throws GeneralSecurityException {
        Objects.requireNonNull(ikm, "ikm must not be null");
        byte[] effectiveSalt = (salt == null || salt.length == 0) ? new byte[HASH_LEN] : salt;
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(effectiveSalt, "HmacSHA256"));
        return hmac.doFinal(ikm);
    }

    /**
     * RFC 5869 HKDF-Expand: expands {@code prk} with {@code info} into {@code length} bytes.
     */
    public static byte[] hkdfExpand(byte[] prk, byte[] info, int length) throws GeneralSecurityException {
        Objects.requireNonNull(prk, "prk must not be null");
        if (length <= 0 || length > 255 * HASH_LEN) {
            throw new IllegalArgumentException("Invalid HKDF output length: " + length);
        }
        byte[] effectiveInfo = (info == null) ? new byte[0] : info;
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(prk, "HmacSHA256"));

        byte[] okm = new byte[length];
        byte[] t = new byte[0];
        int offset = 0;
        byte counter = 1;

        while (offset < length) {
            hmac.reset();
            hmac.update(t);
            hmac.update(effectiveInfo);
            hmac.update(counter);
            t = hmac.doFinal();

            int toCopy = Math.min(t.length, length - offset);
            System.arraycopy(t, 0, okm, offset, toCopy);
            offset += toCopy;
            counter++;
        }
        return okm;
    }
}
