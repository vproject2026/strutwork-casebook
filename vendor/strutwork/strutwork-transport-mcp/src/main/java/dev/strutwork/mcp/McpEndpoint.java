package dev.strutwork.mcp;

import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.ResponseRedactor;
import dev.strutwork.core.spi.TransportHeaders;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serves tools over the Model Context Protocol (streamable HTTP without sessions, so any instance can answer).
 * Every request needs a credential, even one that only lists tools.
 */
public final class McpEndpoint extends HttpServlet {

    private static final long serialVersionUID = 1L;
    private static final String BEARER = "Bearer ";
    private static final String CALLER = McpEndpoint.class.getName() + ".caller";

    /**
     * @param path           where the tools are served
     * @param allowedOrigins browser origins that may connect
     */
    public record Settings(String name, String version, String path, List<String> allowedOrigins) {
    }

    private final transient Settings settings;
    private final transient ServiceRegistry registry;
    private final transient ServiceEntryPoint endpoint;
    private final transient ResponseRedactor redactor;
    private final transient JsonMapper mapper;
    private final transient StructuredLogger log;
    private transient HttpServletStatelessServerTransport transport;
    private transient McpStatelessSyncServer server;

    public McpEndpoint(Settings settings, ServiceRegistry registry, ServiceEntryPoint endpoint, ResponseRedactor redactor,
                       JsonMapper mapper, StructuredLogger log) {
        this.settings = settings;
        this.registry = registry;
        this.endpoint = endpoint;
        this.redactor = redactor;
        this.mapper = mapper;
        this.log = log;
    }

    /** Runs when the web server starts; by then all services are registered. */
    @Override
    public void init() {
        ToolCatalog catalog = new ToolCatalog(registry, endpoint, redactor, mapper, log);
        transport = HttpServletStatelessServerTransport.builder()
                .jsonMapper(new JacksonMcpJsonMapper(JsonMapper.shared()))
                .messageEndpoint(settings.path())
                // Stops web pages in a user's browser from reaching a server that trusts the user's network.
                .httpHeaderValidator(DefaultServerTransportSecurityValidator.builder().allowedOrigins(settings.allowedOrigins()).build())
                .maxRequestSize(endpoint.maxBodyBytes())
                .contextExtractor(McpEndpoint::context)
                .build();
        // The entry point validates arguments, with messages that do not repeat what was sent.
        server = McpServer.sync(transport).serverInfo(settings.name(), settings.version())
                .capabilities(ServerCapabilities.builder().tools(false).build())
                .immediateExecution(true)
                .validateToolInputs(false)
                .addToolFilter(catalog::visible)
                .tools(catalog.specifications())
                .build();
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        Optional<Principal> caller = endpoint.authenticate(credential(request));
        if (caller.isEmpty()) {
            response.setHeader("WWW-Authenticate", "Bearer");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        request.setAttribute(CALLER, caller.get());
        response.setHeader("Cache-Control", "no-store");
        transport.service(request, response);
    }

    @Override
    public void destroy() {
        if (server != null) {
            server.close();
        }
    }

    private static McpTransportContext context(HttpServletRequest request) {
        Map<String, Object> values = new HashMap<>();
        values.put(ToolCatalog.PRINCIPAL, request.getAttribute(CALLER));
        values.put(ToolCatalog.CREDENTIAL, credential(request));
        for (String header : List.of(TransportHeaders.TRACE_ID, TransportHeaders.ON_BEHALF_OF)) {
            if (request.getHeader(header) != null) {
                values.put(header, request.getHeader(header));
            }
        }
        return McpTransportContext.create(values);
    }

    private static String credential(HttpServletRequest request) {
        String bearer = request.getHeader("Authorization");
        return bearer != null && bearer.regionMatches(true, 0, BEARER, 0, BEARER.length())
                ? bearer.substring(BEARER.length()).trim() : request.getHeader(TransportHeaders.API_KEY);
    }
}
