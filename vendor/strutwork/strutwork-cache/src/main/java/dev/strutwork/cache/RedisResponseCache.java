package dev.strutwork.cache;

import dev.strutwork.core.spi.ResponseCache;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SetArgs;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * Shared store. Eviction increments a generation number that is part of every key,
 * so it takes effect on all instances at once and never scans the keyspace; old entries expire by TTL.
 */
public final class RedisResponseCache implements ResponseCache, AutoCloseable {

    private final RedisClient client;
    private final String prefix;
    private volatile StatefulRedisConnection<String, byte[]> connection;

    /** The connection opens on first use, so the application can start while Redis is down. */
    public RedisResponseCache(String uri, String applicationName, Duration timeout) {
        RedisURI redisUri = RedisURI.create(uri);
        redisUri.setTimeout(timeout);
        this.client = RedisClient.create(redisUri);
        this.client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .timeoutOptions(TimeoutOptions.enabled(timeout)).build());
        this.prefix = "strutwork:" + applicationName + ":";
    }

    @Override
    public Optional<byte[]> get(String namespace, String key) {
        return Optional.ofNullable(connection().sync().get(entryKey(namespace, key)));
    }

    @Override
    public void put(String namespace, String key, byte[] value, Duration ttl) {
        connection().sync().set(entryKey(namespace, key), value, SetArgs.Builder.px(ttl.toMillis()));
    }

    @Override
    public void evictNamespace(String namespace) {
        connection().sync().incr(prefix + "gen:" + namespace);
    }

    @Override
    public void close() {
        client.shutdown();
    }

    private String entryKey(String namespace, String key) {
        byte[] generation = connection().sync().get(prefix + "gen:" + namespace);
        String current = generation == null ? "0" : new String(generation, StandardCharsets.US_ASCII);
        return prefix + namespace + ":" + current + ":" + key;
    }

    private StatefulRedisConnection<String, byte[]> connection() {
        StatefulRedisConnection<String, byte[]> open = connection;
        if (open == null) {
            synchronized (this) {
                open = connection;
                if (open == null) {
                    open = client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
                    connection = open;
                }
            }
        }
        return open;
    }
}
