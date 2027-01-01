package dev.strutwork.boot;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.spi.Masker;
import dev.strutwork.core.spi.ResponseRedactor;
import dev.strutwork.mcp.McpEndpoint;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;

/** Off unless switched on, because it opens the application to agents. */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(McpEndpoint.class)
@ConditionalOnProperty("strutwork.mcp.enabled")
public class StrutworkMcpAutoConfiguration {

    @Bean
    ServletRegistrationBean<McpEndpoint> strutworkMcpEndpoint(@Value("${spring.application.name:strutwork}") String name,
                                                              StrutworkProperties properties, ServiceRegistry registry,
                                                              ServiceEntryPoint endpoint, ResponseRedactor redactor,
                                                              StrutworkJson json, Masker masker) {
        String path = properties.mcp().path();
        McpEndpoint servlet = new McpEndpoint(new McpEndpoint.Settings(name, "1", path, properties.mcp().allowedOrigins()), registry,
                endpoint, redactor, json.mapper(), new StructuredLogger(McpEndpoint.class, masker));
        ServletRegistrationBean<McpEndpoint> registration = new ServletRegistrationBean<>(servlet, path);
        registration.setLoadOnStartup(1);
        return registration;
    }
}
