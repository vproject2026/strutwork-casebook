package dev.strutwork.core.engine;

import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.service.CachePolicy;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResponseCache;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Primary lookup before the service runs and stale fallback after it fails.
 * A broken cache store slows requests down but never fails them.
 */
public final class CacheInterceptor implements ServiceInterceptor {

    private static final String FRESH = "fresh:";
    private static final String STALE = "stale:";

    private final ResponseCache cache;
    private final JsonMapper mapper;
    private final StructuredLogger log;

    public CacheInterceptor(ResponseCache cache, JsonMapper mapper, StructuredLogger log) {
        this.cache = cache;
        this.mapper = mapper;
        this.log = log;
    }

    @Override
    public int order() {
        return CACHE;
    }

    @Override
    public <I, O> ServiceResponse<O> intercept(StrutService<I, O> service, I request, ExecutionContext context, Chain<O> next) {
        ServiceDescriptor<I, O> descriptor = service.descriptor();
        CachePolicy policy = descriptor.cachePolicy().orElse(null);
        ServiceResponse<O> response = policy == null ? next.proceed() : cached(service, request, context, policy, next);
        if (response.status().isSuccess()) {
            descriptor.evicts().forEach(this::evict);
        }
        return response;
    }

    private <I, O> ServiceResponse<O> cached(StrutService<I, O> service, I request, ExecutionContext context,
                                        CachePolicy policy, Chain<O> next) {
        ServiceDescriptor<I, O> descriptor = service.descriptor();
        String key = key(service.cacheIdentity(request), policy, context);
        if (!(context.refresh() && policy.allowRefresh())) {
            Optional<O> hit = read(descriptor, FRESH + key);
            if (hit.isPresent()) {
                return ServiceResponse.success(descriptor.id(), context.traceId(), hit.get()).withMeta("cache", "hit");
            }
        }
        ServiceResponse<O> response = next.proceed();
        if (response.status().isSuccess() && response.body() != null) {
            write(descriptor.id(), FRESH + key, response.body(), policy.ttl());
            if (!policy.staleTtl().isZero()) {
                write(descriptor.id(), STALE + key, response.body(), policy.staleTtl());
            }
        } else if (response.status().isSystemFailure() && !policy.staleTtl().isZero()) {
            Optional<O> stale = read(descriptor, STALE + key);
            if (stale.isPresent()) {
                log.warn("cache.stale_served", "service", descriptor.id(), "cause", response.head().code());
                return ServiceResponse.success(descriptor.id(), context.traceId(), stale.get()).withMeta("cache", "stale");
            }
        }
        return response;
    }

    private String key(Object request, CachePolicy policy, ExecutionContext context) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((policy.perCaller() ? "u:" + context.principal().id() + (context.onBehalfOf() == null ? "" : "\0" + context.onBehalfOf()) : "shared").getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(mapper.writeValueAsBytes(request));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private <O> Optional<O> read(ServiceDescriptor<?, O> descriptor, String key) {
        try {
            Optional<byte[]> bytes = cache.get(descriptor.id(), key);
            if (bytes.isEmpty()) {
                return Optional.empty();
            }
            JsonNode tree = mapper.readTree(bytes.get());
            return Optional.ofNullable(mapper.treeToValue(tree, descriptor.responseType()));
        } catch (RuntimeException e) {
            log.error("cache.read_failed", e, "service", descriptor.id());
            return Optional.empty();
        }
    }

    private void write(String namespace, String key, Object body, Duration ttl) {
        try {
            cache.put(namespace, key, mapper.writeValueAsBytes(body), ttl);
        } catch (RuntimeException e) {
            log.error("cache.write_failed", e, "service", namespace);
        }
    }

    private void evict(String namespace) {
        try {
            cache.evictNamespace(namespace);
        } catch (RuntimeException e) {
            log.error("cache.evict_failed", e, "service", namespace);
        }
    }
}
