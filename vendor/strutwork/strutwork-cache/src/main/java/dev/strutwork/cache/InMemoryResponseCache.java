package dev.strutwork.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import dev.strutwork.core.spi.ResponseCache;
import java.time.Duration;
import java.util.Optional;

/** Per-instance store. Evictions are not seen by other instances; use Redis when running more than one. */
public final class InMemoryResponseCache implements ResponseCache {

    private record Key(String namespace, String key) {
    }

    private record Entry(byte[] value, Duration ttl) {
    }

    private final Cache<Key, Entry> entries;

    public InMemoryResponseCache(long maxBytes) {
        this.entries = Caffeine.newBuilder()
                .maximumWeight(maxBytes)
                .<Key, Entry>weigher((key, entry) -> entry.value().length + 128)
                .expireAfter(Expiry.<Key, Entry>writing((key, entry) -> entry.ttl()))
                .build();
    }

    @Override
    public Optional<byte[]> get(String namespace, String key) {
        return Optional.ofNullable(entries.getIfPresent(new Key(namespace, key))).map(Entry::value);
    }

    @Override
    public void put(String namespace, String key, byte[] value, Duration ttl) {
        entries.put(new Key(namespace, key), new Entry(value, ttl));
    }

    @Override
    public void evictNamespace(String namespace) {
        entries.asMap().keySet().removeIf(key -> key.namespace().equals(namespace));
    }
}
