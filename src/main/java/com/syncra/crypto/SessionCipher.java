package com.syncra.crypto;

import com.syncra.config.NetworkConfig;
import com.syncra.protocol.Frame;
import com.syncra.protocol.PacketType;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Authenticated encryption (AES-256-GCM) for a single peer session using directional keys
 * and a collision-free 12-byte IV ({@code 4-byte random prefix || 8-byte monotonic counter}).
 */
public final class SessionCipher {

    public static final int IV_LENGTH_BYTES = 12;
    public static final int IV_PREFIX_BYTES = 4;
    public static final int GCM_TAG_BITS = 128;
    public static final int GCM_TAG_BYTES = GCM_TAG_BITS / 8;
    public static final int CIPHERTEXT_OVERHEAD = IV_LENGTH_BYTES + GCM_TAG_BYTES; // 28 bytes

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int AES_256_KEY_BYTES = 32;

    private final SecretKey sendKey;
    private final SecretKey receiveKey;
    private final byte[] sendIvPrefix = new byte[IV_PREFIX_BYTES];
    private final AtomicLong sendCounter = new AtomicLong(0);

    public SessionCipher(SecretKey sendKey, SecretKey receiveKey) {
        this.sendKey = validateAes256Key("sendKey", sendKey);
        this.receiveKey = validateAes256Key("receiveKey", receiveKey);
        new SecureRandom().nextBytes(this.sendIvPrefix);
    }

    public SessionCipher(KeyExchangeManager.SessionKeys keys) {
        this(
                Objects.requireNonNull(keys, "keys must not be null").sendKey(),
                keys.receiveKey()
        );
    }

    private static SecretKey validateAes256Key(String name, SecretKey key) {
        Objects.requireNonNull(key, name + " must not be null");
        byte[] encoded = key.getEncoded();
        if (encoded == null || encoded.length != AES_256_KEY_BYTES) {
            throw new IllegalArgumentException(name + " must be a 256-bit (32-byte) AES key");
        }
        return key;
    }

    /**
     * Encrypts {@code plaintext} with {@code sendKey} and authenticates optional {@code aad}.
     * Output layout: {@code [12B IV || ciphertext || 16B GCM tag]}.
     */
    public byte[] encrypt(byte[] plaintext, byte[] aad) throws GeneralSecurityException {
        Objects.requireNonNull(plaintext, "plaintext must not be null");
        long counter = sendCounter.getAndIncrement();
        byte[] iv = ByteBuffer.allocate(IV_LENGTH_BYTES)
                .put(sendIvPrefix)
                .putLong(counter)
                .array();

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, sendKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
        if (aad != null && aad.length > 0) {
            cipher.updateAAD(aad);
        }
        byte[] ciphertextWithTag = cipher.doFinal(plaintext);

        byte[] out = new byte[IV_LENGTH_BYTES + ciphertextWithTag.length];
        System.arraycopy(iv, 0, out, 0, IV_LENGTH_BYTES);
        System.arraycopy(ciphertextWithTag, 0, out, IV_LENGTH_BYTES, ciphertextWithTag.length);
        return out;
    }

    /**
     * Decrypts {@code ivAndCiphertext} with {@code receiveKey} and verifies optional {@code aad}.
     */
    public byte[] decrypt(byte[] ivAndCiphertext, byte[] aad) throws GeneralSecurityException {
        Objects.requireNonNull(ivAndCiphertext, "ivAndCiphertext must not be null");
        if (ivAndCiphertext.length < CIPHERTEXT_OVERHEAD) {
            throw new AEADBadTagException(
                    "Encrypted payload too short: " + ivAndCiphertext.length + " bytes");
        }

        byte[] iv = Arrays.copyOfRange(ivAndCiphertext, 0, IV_LENGTH_BYTES);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, receiveKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
        if (aad != null && aad.length > 0) {
            cipher.updateAAD(aad);
        }
        return cipher.doFinal(ivAndCiphertext, IV_LENGTH_BYTES, ivAndCiphertext.length - IV_LENGTH_BYTES);
    }

    /**
     * Encrypts {@code plaintext} into an encrypted {@link Frame} whose 16-byte wire header
     * is bound as AES-GCM Associated Authenticated Data (AAD).
     */
    public Frame encryptFrame(PacketType type, int sequenceNo, byte[] plaintext)
            throws GeneralSecurityException {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(plaintext, "plaintext must not be null");

        int expectedEncryptedLen = plaintext.length + CIPHERTEXT_OVERHEAD;
        byte[] aad = Frame.buildHeader(
                NetworkConfig.PROTOCOL_VERSION,
                type,
                Frame.FLAG_ENCRYPTED,
                sequenceNo,
                expectedEncryptedLen
        );
        byte[] encryptedPayload = encrypt(plaintext, aad);
        return Frame.encrypted(type, sequenceNo, encryptedPayload);
    }

    /**
     * Decrypts an encrypted {@link Frame}, verifying both the payload GCM tag and the
     * 16-byte frame header AAD.
     */
    public byte[] decryptFrame(Frame frame) throws GeneralSecurityException {
        Objects.requireNonNull(frame, "frame must not be null");
        if (!frame.isEncrypted()) {
            throw new IllegalArgumentException("Cannot decrypt an unencrypted frame: " + frame.type());
        }
        byte[] aad = frame.encodeHeader();
        return decrypt(frame.payload(), aad);
    }
}
