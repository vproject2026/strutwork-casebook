package dev.strutwork.cache;

import dev.strutwork.core.spi.ResponseCache;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import redis.embedded.RedisServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResponseCacheTest {

    @Test
    void inMemoryStoreHonoursTheContract() throws Exception {
        verifyContract(new InMemoryResponseCache(1_000_000));
    }

    @Test
    void redisStoreHonoursTheContractAndSharesEvictions() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        String uri = "redis://127.0.0.1:" + port;
        RedisServer server = RedisServer.newRedisServer().port(port).setting("bind 127.0.0.1").build();
        server.start();
        try (RedisResponseCache one = new RedisResponseCache(uri, "app", Duration.ofSeconds(2));
             RedisResponseCache two = new RedisResponseCache(uri, "app", Duration.ofSeconds(2))) {
            verifyContract(one);
            one.put("shared", "k", new byte[]{7}, Duration.ofSeconds(30));
            assertThat(two.get("shared", "k")).hasValueSatisfying(v -> assertThat(v).containsExactly(7));
            two.evictNamespace("shared");
            assertThat(one.get("shared", "k")).isEmpty();
        } finally {
            server.stop();
        }
    }

    @Test
    void unreachableRedisFailsPerCallNotAtConstruction() {
        try (RedisResponseCache cache = new RedisResponseCache("redis://127.0.0.1:1", "app", Duration.ofMillis(200))) {
            assertThatThrownBy(() -> cache.get("a", "b")).isInstanceOf(RuntimeException.class);
        }
    }

    private static void verifyContract(ResponseCache cache) throws Exception {
        cache.put("a", "k", new byte[]{1}, Duration.ofSeconds(30));
        cache.put("b", "k", new byte[]{2}, Duration.ofSeconds(30));
        cache.put("a", "short", new byte[]{3}, Duration.ofMillis(50));
        assertThat(cache.get("a", "k")).hasValueSatisfying(v -> assertThat(v).containsExactly(1));
        Thread.sleep(120);
        assertThat(cache.get("a", "short")).isEmpty();
        cache.evictNamespace("a");
        assertThat(cache.get("a", "k")).isEmpty();
        assertThat(cache.get("b", "k")).isPresent();
    }
}
