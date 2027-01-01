package dev.strutwork.mcp;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.model.RawRequest;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResponseRedactor;
import dev.strutwork.core.spi.TransportHeaders;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Turns services that opted in into tools. Calls take the same path as REST and gRPC requests, with the same checks. */
final class ToolCatalog {

    static final String CREDENTIAL = "credential";
    static final String PRINCIPAL = "principal";

    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {
    };

    private final Map<String, ServiceDescriptor<?, ?>> tools = new TreeMap<>();
    private final ServiceRegistry registry;
    private final ServiceEntryPoint endpoint;
    private final ResponseRedactor redactor;
    private final JsonMapper mapper;
    private final StructuredLogger log;

    ToolCatalog(ServiceRegistry registry, ServiceEntryPoint endpoint, ResponseRedactor redactor, JsonMapper mapper, StructuredLogger log) {
        this.registry = registry;
        this.endpoint = endpoint;
        this.redactor = redactor;
        this.mapper = mapper;
        this.log = log;
        registry.all().stream().map(service -> (ServiceDescriptor<?, ?>) service.descriptor())
                .filter(descriptor -> descriptor.toolDescription().isPresent()).forEach(descriptor -> {
                    if (tools.put(toolName(descriptor), descriptor) != null) {
                        throw new IllegalStateException("Two tools are called " + toolName(descriptor));
                    }
                });
    }

    List<SyncToolSpecification> specifications() {
        return tools.values().stream().map(descriptor -> new SyncToolSpecification(tool(descriptor),
                (context, request) -> call(descriptor, context, request))).toList();
    }

    /** Hides tools the caller may not use. This is a courtesy to the model; the call itself is checked again. */
    boolean visible(McpTransportContext context, Tool tool) {
        return context.get(PRINCIPAL) instanceof Principal caller && tools.get(tool.name()) instanceof ServiceDescriptor<?, ?> descriptor
                && descriptor.allows(caller) && outer(descriptor).allows(caller);
    }

    private CallToolResult call(ServiceDescriptor<?, ?> descriptor, McpTransportContext context, CallToolRequest request) {
        try {
            byte[] body = mapper.writeValueAsBytes(request.arguments() == null ? Map.of() : request.arguments());
            ServiceResponse<JsonNode> response = endpoint.handle(new RawRequest(descriptor.id(), "mcp", body,
                    text(context, TransportHeaders.TRACE_ID), text(context, CREDENTIAL), null, false, null,
                    text(context, TransportHeaders.ON_BEHALF_OF), null));
            if (!response.status().isSuccess()) {
                return failure(response.head().code(), response.head().message());
            }
            JsonNode safe = redact(response.body(), outer(descriptor).responseType());
            CallToolResult.Builder result = CallToolResult.builder().addTextContent(mapper.writeValueAsString(safe)).isError(false);
            if (safe.isObject()) {
                result.structuredContent(mapper.convertValue(safe, OBJECT));
            }
            return result.build();
        } catch (RuntimeException e) {
            log.error("mcp.failure", e, "service", descriptor.id());
            return failure("SYSTEM_ERROR", "The tool failed");
        }
    }

    /** The annotations that mark sensitive fields are on the response type, so the tree is read back into it first. */
    private JsonNode redact(JsonNode body, Class<?> type) {
        return redactor.redact(body == null ? mapper.createObjectNode() : mapper.treeToValue(body, type));
    }

    private static CallToolResult failure(String code, String message) {
        return CallToolResult.builder().addTextContent(code + ": " + message).isError(true).build();
    }

    private ServiceDescriptor<?, ?> outer(ServiceDescriptor<?, ?> descriptor) {
        return descriptor.embeddedIn().<ServiceDescriptor<?, ?>>map(id -> registry.require(id).descriptor()).orElse(descriptor);
    }

    private Tool tool(ServiceDescriptor<?, ?> descriptor) {
        return Tool.builder(toolName(descriptor), schema(descriptor.schema().orElseThrow()))
                .description(descriptor.toolDescription().orElseThrow())
                .annotations(ToolAnnotations.builder().readOnlyHint(true).destructiveHint(false).build()).build();
    }

    private Map<String, Object> schema(String location) {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(location)) {
            if (in == null) {
                throw new IllegalStateException("Schema not found on the classpath: " + location);
            }
            return mapper.readValue(in, OBJECT);
        } catch (IOException e) {
            throw new IllegalStateException("Schema could not be read: " + location, e);
        }
    }

    /** Several model providers do not accept dots in tool names. */
    private static String toolName(ServiceDescriptor<?, ?> descriptor) {
        return descriptor.id().replace('.', '_');
    }

    private static String text(McpTransportContext context, String key) {
        return context.get(key) instanceof String value ? value : null;
    }
}
