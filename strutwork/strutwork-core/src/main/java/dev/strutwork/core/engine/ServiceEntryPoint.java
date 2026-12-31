package dev.strutwork.core.engine;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.logging.TraceScope;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.model.RawRequest;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.Authenticator;
import dev.strutwork.core.spi.CallerLimiter;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.spi.RequestGuard;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The single entry point behind every transport: resolve, authenticate, guard, then dispatch. */
public final class ServiceEntryPoint {

    private static final Pattern TRACE_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9_-]{8,128}");
    private static final Pattern USER = Pattern.compile("[A-Za-z0-9._@:-]{1,100}");

    private final ServiceRegistry registry;
    private final ServiceDispatcher dispatcher;
    private final Authenticator authenticator;
    private final CallerLimiter limiter;
    private final List<RequestGuard> guards;
    private final JsonMapper mapper;
    private final StructuredLogger log;
    private final Settings settings;
    private final Semaphore capacity;

    /**
     * @param maxBudget     upper limit for a caller's time budget, also used when the caller gives none
     * @param maxConcurrent requests handled at once; more are refused immediately
     */
    public record Settings(int maxBodyBytes, Duration maxBudget, int maxConcurrent) {
    }

    /** Without limits per caller. */
    public ServiceEntryPoint(ServiceRegistry registry, ServiceDispatcher dispatcher, Authenticator authenticator,
                      List<RequestGuard> guards, JsonMapper mapper, StructuredLogger log, Settings settings) {
        this(registry, dispatcher, authenticator, caller -> true, guards, mapper, log, settings);
    }

    public ServiceEntryPoint(ServiceRegistry registry, ServiceDispatcher dispatcher, Authenticator authenticator, CallerLimiter limiter,
                      List<RequestGuard> guards, JsonMapper mapper, StructuredLogger log, Settings settings) {
        this.registry = registry;
        this.dispatcher = dispatcher;
        this.authenticator = authenticator;
        this.limiter = limiter;
        this.guards = List.copyOf(guards);
        this.mapper = mapper;
        this.log = log;
        this.settings = settings;
        this.capacity = new Semaphore(settings.maxConcurrent());
    }

    public int maxBodyBytes() {
        return settings.maxBodyBytes();
    }

    public ServiceResponse<JsonNode> handle(RawRequest raw) {
        // An unusable trace id is replaced rather than echoed, so callers cannot inject text into logs.
        String traceId = raw.traceId() != null && TRACE_ID.matcher(raw.traceId()).matches()
                ? raw.traceId() : UUID.randomUUID().toString();
        try (TraceScope ignored = TraceScope.open(traceId)) {
            try {
                return admit(raw, traceId);
            } catch (RuntimeException e) {
                if (StrutworkExceptions.from(e).status().isSystemFailure()) {
                    log.error("endpoint.failure", e, "channel", raw.channel());
                }
                return StrutworkExceptions.toResponse(raw.serviceId(), traceId, e);
            }
        }
    }

    private ServiceResponse<JsonNode> admit(RawRequest raw, String traceId) {
        if (raw.principal() != null) {
            // Events are already limited by their consumer, and refusing one could send it to the dead letters.
            return process(raw, traceId);
        }
        if (!capacity.tryAcquire()) {
            throw new SystemException(Outcome.OVERLOADED, "OVERLOADED", "The service is handling too many requests", null);
        }
        try {
            return process(raw, traceId);
        } finally {
            capacity.release();
        }
    }

    private ServiceResponse<JsonNode> process(RawRequest raw, String traceId) {
        ServiceDescriptor<?, ?> descriptor = registry.require(raw.serviceId()).descriptor();
        // An event binding is configured by the operator, so it may name an internal service.
        if (!descriptor.exposed() && raw.principal() == null) {
            // Same answer as an unknown id, so internal services cannot be discovered.
            registry.require(null);
        }
        Principal principal = identify(raw);
        if (principal.isAnonymous() && !descriptor.publicAccess()) {
            throw new BusinessException(Outcome.UNAUTHENTICATED, "UNAUTHENTICATED", "A valid credential is required");
        }
        if (raw.principal() == null && !limiter.tryAcquire(principal)) {
            throw new BusinessException(Outcome.RATE_LIMITED, "RATE_LIMITED", "The caller has used up its requests for now");
        }
        JsonNode body = parse(raw.body());
        guards.forEach(guard -> guard.check(descriptor, body));

        ExecutionContext context = ExecutionContext.of(traceId, principal, raw.channel(), budget(raw.budget()))
                .withRefresh(raw.refresh()).withOnBehalfOf(user(raw, principal));
        String target = descriptor.id();
        Optional<String> outer = descriptor.embeddedIn();
        if (outer.isPresent()) {
            target = outer.get();
            context = context.withEmbeddedService(descriptor.id());
        }
        return dispatcher.dispatch(target, body, context.withIdempotencyKey(key(raw, registry.require(target))));
    }

    /** For transports that must know the caller before there is a request to handle. */
    public Optional<Principal> authenticate(String credential) {
        return credential == null || credential.isBlank() ? Optional.empty() : authenticator.authenticate(credential);
    }

    private static String user(RawRequest raw, Principal principal) {
        if (raw.onBehalfOf() == null) {
            return null;
        }
        if (!principal.mayActForUsers()) {
            throw new BusinessException(Outcome.FORBIDDEN, "MAY_NOT_ACT_FOR_USERS", "The caller may not act for other users");
        }
        if (!USER.matcher(raw.onBehalfOf()).matches()) {
            throw BusinessException.invalid("The user id is not valid");
        }
        return raw.onBehalfOf();
    }

    private static String key(RawRequest raw, StrutService<?, ?> service) {
        if (raw.idempotencyKey() == null || service.descriptor().readOnly()) {
            return null;
        }
        if (!IDEMPOTENCY_KEY.matcher(raw.idempotencyKey()).matches()) {
            throw BusinessException.invalid("The idempotency key must be 8 to 128 letters, digits, '-' or '_'");
        }
        if (!service.acceptsIdempotencyKey()) {
            // Ignoring the key would let the caller believe that a repeat is safe.
            throw new BusinessException(Outcome.INVALID_REQUEST, "IDEMPOTENCY_NOT_SUPPORTED", "This service does not accept an idempotency key");
        }
        return raw.idempotencyKey();
    }

    private Principal identify(RawRequest raw) {
        if (raw.principal() != null) {
            return raw.principal();
        }
        if (raw.credential() == null || raw.credential().isBlank()) {
            return Principal.ANONYMOUS;
        }
        return authenticator.authenticate(raw.credential()).orElseThrow(() ->
                new BusinessException(Outcome.UNAUTHENTICATED, "UNAUTHENTICATED", "A valid credential is required"));
    }

    private JsonNode parse(byte[] body) {
        if (body == null || body.length == 0) {
            return mapper.createObjectNode();
        }
        if (body.length > settings.maxBodyBytes()) {
            throw BusinessException.invalid("The request body is too large");
        }
        try {
            return mapper.readTree(body);
        } catch (JacksonException e) {
            throw BusinessException.invalid("The request body is not valid JSON");
        }
    }

    private Duration budget(Duration requested) {
        if (requested == null || requested.isNegative() || requested.compareTo(settings.maxBudget()) > 0) {
            return settings.maxBudget();
        }
        return requested;
    }
}
