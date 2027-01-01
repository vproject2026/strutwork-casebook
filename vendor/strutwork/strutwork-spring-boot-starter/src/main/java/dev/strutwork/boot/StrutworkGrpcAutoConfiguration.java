package dev.strutwork.boot;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.grpc.GrpcRemoteTransport;
import dev.strutwork.grpc.GrpcServer;
import java.io.File;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@AutoConfiguration(before = StrutworkOrchestrationAutoConfiguration.class)
@ConditionalOnClass(GrpcServer.class)
public class StrutworkGrpcAutoConfiguration {

    @Bean
    GrpcRemoteTransport strutworkGrpcRemoteTransport(StrutworkJson json) {
        return new GrpcRemoteTransport(json.mapper());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty("strutwork.grpc.enabled")
    static class Server {

        @Bean(destroyMethod = "")
        GrpcServer strutworkGrpcServer(StrutworkProperties properties, ServiceEntryPoint endpoint, StrutworkJson json) {
            StrutworkProperties.Grpc grpc = properties.grpc();
            File certificate = grpc.certificate() == null ? null : new File(grpc.certificate());
            File key = grpc.privateKey() == null ? null : new File(grpc.privateKey());
            return new GrpcServer(new GrpcServer.Settings(grpc.port(), certificate, key), endpoint, json.mapper());
        }

        @Bean
        SmartLifecycle strutworkGrpcLifecycle(GrpcServer server) {
            return new StrutworkLifecycle(server::start, server::close);
        }
    }
}
