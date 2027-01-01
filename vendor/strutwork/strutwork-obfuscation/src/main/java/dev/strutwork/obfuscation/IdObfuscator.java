package dev.strutwork.obfuscation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.OptionalLong;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Turns database ids into opaque public ids, so that callers cannot count or guess records.
 * The same id always gives the same result, which means the key cannot be rotated without changing public ids.
 * This hides ids; it does not replace an authorization check.
 */
public final class IdObfuscator {

    private static final int TAG_BYTES = 8;

    private final SecretKeySpec key;

    public IdObfuscator(byte[] key) {
        if (key.length != 32) {
            throw new IllegalArgumentException("The id key must be 32 bytes");
        }
        this.key = new SecretKeySpec(key, "AES");
    }

    /** @param type record type such as {@code order}; an id encoded for one type is rejected for another */
    public String encode(String type, long id) {
        byte[] block = ByteBuffer.allocate(16).putLong(id).put(tag(type)).array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(crypt(Cipher.ENCRYPT_MODE, block));
    }

    /** Empty when the value was not produced by {@link #encode} for this type. */
    public OptionalLong decode(String type, String publicId) {
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(publicId);
        } catch (IllegalArgumentException e) {
            return OptionalLong.empty();
        }
        if (raw.length != 16) {
            return OptionalLong.empty();
        }
        byte[] block = crypt(Cipher.DECRYPT_MODE, raw);
        boolean genuine = MessageDigest.isEqual(tag(type), Arrays.copyOfRange(block, 8, 16));
        return genuine ? OptionalLong.of(ByteBuffer.wrap(block).getLong()) : OptionalLong.empty();
    }

    private byte[] crypt(int mode, byte[] block) {
        try {
            // Exactly one block with an embedded tag, so ECB's repeated-block weakness does not apply.
            Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(mode, key);
            return cipher.doFinal(block);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Id obfuscation failed", e);
        }
    }

    private static byte[] tag(String type) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(type.getBytes(StandardCharsets.UTF_8));
            return Arrays.copyOf(hash, TAG_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
