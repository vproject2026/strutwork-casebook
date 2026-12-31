package dev.casebook;

import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.AdapterRequest;
import dev.strutwork.core.spi.AdapterResponse;
import dev.strutwork.core.spi.IntegrationAdapter;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Speaks MCP over standard input and output to the Stateful Swarms Blackboard server, which runs as a child process.
 * The request path is the tool name. A call that fails on the way drops the process; the next attempt starts a new one.
 * That is safe because boards are on disk and every write carries an idempotency key.
 */
@Component
class BlackboardAdapter implements IntegrationAdapter {

    static final String ID = "blackboard";
    private static final Logger LOG = LoggerFactory.getLogger(BlackboardAdapter.class);
    private static final TypeReference<Map<String, Object>> ARGUMENTS = new TypeReference<>() { };

    private final BlackboardSettings settings;
    private final JsonMapper mapper = JsonMapper.shared();
    private McpSyncClient client;

    BlackboardAdapter(BlackboardSettings settings) throws IOException {
        if (!Files.isRegularFile(settings.server())) {
            throw new IllegalStateException("Blackboard server not found: " + settings.server());
        }
        Files.createDirectories(settings.storageDir());
        Files.createDirectories(settings.evidenceDir());
        this.settings = settings;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public AdapterResponse exchange(AdapterRequest request, ExecutionContext context) {
        McpSyncClient current = null;
        McpSchema.CallToolResult result;
        try {
            current = connect();
            result = current.callTool(McpSchema.CallToolRequest.builder(request.path())
                    .arguments(mapper.convertValue(request.body(), ARGUMENTS)).build());
        } catch (RuntimeException e) {
            drop(current);
            throw new SystemException(Outcome.DOWNSTREAM_ERROR, "BLACKBOARD_UNAVAILABLE", "The blackboard did not answer", e);
        }
        String text = result.content().isEmpty() ? "" : ((McpSchema.TextContent) result.content().getFirst()).text();
        if (!Boolean.TRUE.equals(result.isError())) {
            return new AdapterResponse(200, mapper.readTree(text));
        }
        JsonNode body;
        try {
            body = mapper.readTree(text);
        } catch (RuntimeException e) {
            // Arguments the server's own schema refuses come back as plain text.
            throw new SystemException(Outcome.SYSTEM_ERROR, "BLACKBOARD_REFUSED", "The blackboard refused the call: " + text, e);
        }
        return switch (body.path("error").path("code").asString("")) {
            case "lock_timeout" -> throw new SystemException(Outcome.TIMEOUT, "BLACKBOARD_BUSY", "The board is locked by another writer", null);
            case "not_found" -> new AdapterResponse(404, body);
            default -> new AdapterResponse(422, body);
        };
    }

    private synchronized McpSyncClient connect() {
        if (client == null) {
            ServerParameters server = ServerParameters.builder(settings.node()).args(settings.server().toString())
                    .addEnvVar("BLACKBOARD_STORAGE_DIR", settings.storageDir().toString())
                    .addEnvVar("BLACKBOARD_CORPUS_DIR", settings.evidenceDir().toString())
                    .build();
            StdioClientTransport transport = new StdioClientTransport(server, new JacksonMcpJsonMapper(mapper));
            transport.setStdErrorHandler(line -> LOG.warn("blackboard: {}", line));
            McpSyncClient created = McpClient.sync(transport)
                    .clientInfo(new McpSchema.Implementation("casebook", "0.1.0"))
                    .requestTimeout(Duration.ofSeconds(2)).initializationTimeout(Duration.ofSeconds(5)).build();
            try {
                created.initialize();
            } catch (RuntimeException e) {
                created.close();
                throw e;
            }
            client = created;
        }
        return client;
    }

    /** Only the client that failed is dropped, so one failure does not take down the replacement. */
    private synchronized void drop(McpSyncClient failed) {
        if (failed != null && failed == client) {
            client = null;
            failed.close();
        }
    }

    @PreDestroy
    synchronized void close() {
        if (client != null) {
            client.closeGracefully();
            client = null;
        }
    }
}
