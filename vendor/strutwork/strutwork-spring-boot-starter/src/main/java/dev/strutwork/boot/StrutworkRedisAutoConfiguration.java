package dev.strutwork.boot;

import dev.strutwork.cache.RedisResponseCache;
import dev.strutwork.core.spi.ResponseCache;
import dev.strutwork.obfuscation.FieldCipher;
import io.lettuce.core.RedisClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@AutoConfiguration(before = StrutworkCoreAutoConfiguration.class)
@ConditionalOnClass(RedisClient.class)
@ConditionalOnProperty(name = "strutwork.cache.store", havingValue = "redis")
public class StrutworkRedisAutoConfiguration {

    @Bean
    RedisResponseCache strutworkRedisStore(StrutworkProperties properties, @Value("${spring.application.name:strutwork}") String application) {
        return new RedisResponseCache(properties.cache().redisUri(), application, properties.cache().redisTimeout());
    }

    @Bean
    @Primary
    ResponseCache strutworkRedisCache(RedisResponseCache store, StrutworkProperties properties, ObjectProvider<FieldCipher> cipher) {
        return StrutworkCoreAutoConfiguration.maybeEncrypt(store, properties, cipher);
    }
}
