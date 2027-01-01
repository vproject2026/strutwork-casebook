package dev.strutwork.core.spi;

import java.time.Duration;
import java.util.Optional;

/** Byte store for service responses. A namespace is a service id and can be evicted as a unit. */
public interface ResponseCache {

    Optional<byte[]> get(String namespace, String key);

    void put(String namespace, String key, byte[] value, Duration ttl);

    void evictNamespace(String namespace);
}
