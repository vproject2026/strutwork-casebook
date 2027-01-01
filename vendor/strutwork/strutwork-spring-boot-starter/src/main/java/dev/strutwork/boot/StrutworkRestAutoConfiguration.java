package dev.strutwork.boot;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.rest.GatewayController;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(GatewayController.class)
public class StrutworkRestAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    GatewayController strutworkGatewayController(ServiceEntryPoint endpoint) {
        return new GatewayController(endpoint);
    }
}
