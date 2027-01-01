package dev.strutwork.validation;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.RequestGuard;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** Validates requests of services that declare a JSON Schema (draft 2020-12). Schemas load from the classpath only. */
public final class JsonSchemaGuard implements RequestGuard {

    private static final int MAX_REPORTED = 5;

    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private final Map<String, Schema> schemas = new ConcurrentHashMap<>();

    @Override
    public void check(ServiceDescriptor<?, ?> descriptor, JsonNode body) {
        descriptor.schema().ifPresent(location -> {
            List<Error> errors = load(location).validate(body);
            if (!errors.isEmpty()) {
                // Reports the location and rule only; the default messages can repeat the submitted value.
                throw BusinessException.invalid("Invalid request: " + errors.stream().limit(MAX_REPORTED)
                        .map(e -> (e.getProperty() == null ? path(e) : path(e) + "/" + e.getProperty()) + " fails '" + e.getKeyword() + "'")
                        .distinct().collect(Collectors.joining("; ")));
            }
        });
    }

    /** Compiles the schema; called at startup so that a missing file stops the application. */
    public Schema load(String location) {
        return schemas.computeIfAbsent(location, name -> {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            try (InputStream in = loader.getResourceAsStream(name)) {
                if (in == null) {
                    throw new IllegalStateException("Schema not found on the classpath: " + name);
                }
                return registry.getSchema(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IllegalStateException("Schema could not be read: " + name, e);
            }
        });
    }

    private static String path(Error error) {
        return String.valueOf(error.getInstanceLocation());
    }
}
