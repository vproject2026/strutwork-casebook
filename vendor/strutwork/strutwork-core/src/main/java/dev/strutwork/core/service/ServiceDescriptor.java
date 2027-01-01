package dev.strutwork.core.service;

import dev.strutwork.core.model.Principal;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Everything the framework needs to know about a service without running it. */
public final class ServiceDescriptor<I, O> {

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9]*([.-][a-z0-9]+)*");

    private final String id;
    private final Class<I> requestType;
    private final Class<O> responseType;
    private final boolean exposed;
    private final boolean publicAccess;
    private final Set<String> roles;
    private final CachePolicy cachePolicy;
    private final List<String> evicts;
    private final String schema;
    private final String embeddedIn;
    private final boolean readOnly;
    private final String toolDescription;

    private ServiceDescriptor(Builder<I, O> b) {
        this.id = b.id;
        this.requestType = b.requestType;
        this.responseType = b.responseType;
        this.exposed = b.exposed;
        this.publicAccess = b.publicAccess;
        this.roles = Set.copyOf(b.roles);
        this.cachePolicy = b.cachePolicy;
        this.evicts = List.copyOf(b.evicts);
        this.schema = b.schema;
        this.embeddedIn = b.embeddedIn;
        this.readOnly = b.readOnly;
        this.toolDescription = b.toolDescription;
    }

    /** Services are internal and require an authenticated caller unless the builder says otherwise. */
    public static <I, O> Builder<I, O> of(String id, Class<I> requestType, Class<O> responseType) {
        return new Builder<>(id, requestType, responseType);
    }

    public String id() {
        return id;
    }

    public Class<I> requestType() {
        return requestType;
    }

    public Class<O> responseType() {
        return responseType;
    }

    /** True when transports may call the service; false when only local code may. */
    public boolean exposed() {
        return exposed;
    }

    public boolean publicAccess() {
        return publicAccess;
    }

    /** The caller needs at least one of these. Empty means any authenticated caller. */
    public Set<String> roles() {
        return roles;
    }

    public Optional<CachePolicy> cachePolicy() {
        return Optional.ofNullable(cachePolicy);
    }

    /** Services whose cached responses become invalid when this one succeeds. */
    public List<String> evicts() {
        return evicts;
    }

    /** Classpath location of a JSON Schema for the request. */
    public Optional<String> schema() {
        return Optional.ofNullable(schema);
    }

    /** Outer orchestration that runs in place of this service when a transport calls it. */
    public Optional<String> embeddedIn() {
        return Optional.ofNullable(embeddedIn);
    }

    /** True when the service changes nothing. Unless declared, a service is assumed to change data. */
    public boolean readOnly() {
        return readOnly;
    }

    /** What the service does, written for a language model. Present only when agents may use it as a tool. */
    public Optional<String> toolDescription() {
        return Optional.ofNullable(toolDescription);
    }

    public boolean allows(Principal caller) {
        return publicAccess || (!caller.isAnonymous() && (roles.isEmpty() || roles.stream().anyMatch(caller.roles()::contains)));
    }

    public static final class Builder<I, O> {
        private final String id;
        private final Class<I> requestType;
        private final Class<O> responseType;
        private boolean exposed;
        private boolean publicAccess;
        private final Set<String> roles = new HashSet<>();
        private CachePolicy cachePolicy;
        private List<String> evicts = List.of();
        private String schema;
        private String embeddedIn;
        private boolean readOnly;
        private String toolDescription;

        private Builder(String id, Class<I> requestType, Class<O> responseType) {
            if (!ID.matcher(id).matches()) {
                throw new IllegalArgumentException("Invalid service id: " + id);
            }
            this.id = id;
            this.requestType = Objects.requireNonNull(requestType);
            this.responseType = Objects.requireNonNull(responseType);
        }

        public Builder<I, O> exposed() {
            this.exposed = true;
            return this;
        }

        public Builder<I, O> publicAccess() {
            this.publicAccess = true;
            return this;
        }

        public Builder<I, O> roles(String... anyOf) {
            this.roles.addAll(List.of(anyOf));
            return this;
        }

        public Builder<I, O> cache(CachePolicy policy) {
            this.cachePolicy = policy;
            return this;
        }

        public Builder<I, O> evicts(String... serviceIds) {
            this.evicts = List.of(serviceIds);
            return this;
        }

        public Builder<I, O> schema(String classpathLocation) {
            this.schema = classpathLocation;
            return this;
        }

        public Builder<I, O> embeddedIn(String outerServiceId) {
            this.embeddedIn = outerServiceId;
            return this;
        }

        /** Declares that the service changes nothing. Local services it calls must be declared read-only too. */
        public Builder<I, O> readOnly() {
            this.readOnly = true;
            return this;
        }

        /** Lets agents use the service as a tool. Only read-only services qualify, because nothing asks for approval yet. */
        public Builder<I, O> tool(String description) {
            this.toolDescription = description;
            return this;
        }

        public ServiceDescriptor<I, O> build() {
            if (toolDescription != null && !(exposed && readOnly && schema != null && !toolDescription.isBlank())) {
                throw new IllegalStateException(id + " can be a tool only if it is exposed, read-only, and has a schema and a description");
            }
            if (publicAccess && !roles.isEmpty()) {
                throw new IllegalStateException(id + " cannot be public and require roles");
            }
            return new ServiceDescriptor<>(this);
        }
    }
}
