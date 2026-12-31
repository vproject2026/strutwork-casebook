package dev.strutwork.obfuscation;

import dev.strutwork.core.spi.ResponseCache;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/** Encrypts cached responses before they reach the store. */
public final class EncryptedResponseCache implements ResponseCache {

    private final ResponseCache delegate;
    private final FieldCipher cipher;

    public EncryptedResponseCache(ResponseCache delegate, FieldCipher cipher) {
        this.delegate = delegate;
        this.cipher = cipher;
    }

    @Override
    public Optional<byte[]> get(String namespace, String key) {
        return delegate.get(namespace, key)
                .map(bytes -> cipher.decrypt(new String(bytes, StandardCharsets.US_ASCII), purpose(namespace, key)));
    }

    @Override
    public void put(String namespace, String key, byte[] value, Duration ttl) {
        delegate.put(namespace, key, cipher.encrypt(value, purpose(namespace, key)).getBytes(StandardCharsets.US_ASCII), ttl);
    }

    @Override
    public void evictNamespace(String namespace) {
        delegate.evictNamespace(namespace);
    }

    private static String purpose(String namespace, String key) {
        return "cache|" + namespace + "|" + key;
    }
}
