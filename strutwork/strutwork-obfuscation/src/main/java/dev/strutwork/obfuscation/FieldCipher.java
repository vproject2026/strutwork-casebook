package dev.strutwork.obfuscation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Collectors;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM encryption for stored values. Output is {@code keyId:base64url(iv + ciphertext)}.
 * To rotate, add a key, make it active, and keep the old one until its data has been rewritten.
 */
public final class FieldCipher {

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final Map<String, SecretKey> keys;
    private final String activeKeyId;
    private final SecureRandom random = new SecureRandom();

    /** @param keys key id to 32-byte key */
    public FieldCipher(Map<String, byte[]> keys, String activeKeyId) {
        this.keys = keys.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> {
            if (e.getValue().length != 32) {
                throw new IllegalArgumentException("Encryption key " + e.getKey() + " must be 32 bytes");
            }
            if (e.getKey().contains(":")) {
                throw new IllegalArgumentException("Encryption key ids must not contain ':'");
            }
            return new SecretKeySpec(e.getValue(), "AES");
        }));
        if (activeKeyId == null || !this.keys.containsKey(activeKeyId)) {
            throw new IllegalArgumentException("Active encryption key is not configured");
        }
        this.activeKeyId = activeKeyId;
    }

    /** @param purpose binds the ciphertext to its use, for example {@code customer.email}; decryption needs the same value */
    public String encrypt(byte[] plain, String purpose) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, keys.get(activeKeyId), iv, purpose).doFinal(plain);
            byte[] out = ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array();
            return activeKeyId + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public byte[] decrypt(String sealed, String purpose) {
        int colon = sealed.indexOf(':');
        SecretKey key = colon < 1 ? null : keys.get(sealed.substring(0, colon));
        if (key == null) {
            throw new IllegalArgumentException("Value was encrypted with an unknown key");
        }
        byte[] raw = Base64.getUrlDecoder().decode(sealed.substring(colon + 1));
        if (raw.length <= IV_BYTES) {
            throw new IllegalArgumentException("Encrypted value is malformed");
        }
        try {
            return cipher(Cipher.DECRYPT_MODE, key, java.util.Arrays.copyOf(raw, IV_BYTES), purpose)
                    .doFinal(raw, IV_BYTES, raw.length - IV_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Encrypted value failed authentication", e);
        }
    }

    public String encryptText(String plain, String purpose) {
        return encrypt(plain.getBytes(StandardCharsets.UTF_8), purpose);
    }

    public String decryptText(String sealed, String purpose) {
        return new String(decrypt(sealed, purpose), StandardCharsets.UTF_8);
    }

    private static Cipher cipher(int mode, SecretKey key, byte[] iv, String purpose) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
