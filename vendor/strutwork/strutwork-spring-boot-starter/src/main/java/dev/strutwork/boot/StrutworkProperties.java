package dev.strutwork.boot;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** All settings of the framework, under {@code strutwork}. */
@ConfigurationProperties("strutwork")
public record StrutworkProperties(@DefaultValue Endpoint endpoint, @DefaultValue Security security, @DefaultValue Validation validation,
                           @DefaultValue Obfuscation obfuscation, @DefaultValue Resilience resilience, @DefaultValue Cache cache,
                           @DefaultValue Orchestration orchestration, @DefaultValue Map<String, Adapter> adapters,
                           @DefaultValue Map<String, Remote> remotes, @DefaultValue Map<String, Database> databases,
                           @DefaultValue Messaging messaging, @DefaultValue Grpc grpc, @DefaultValue Mcp mcp) {

    /**
     * @param maxBudget     longest time one request may take, including everything it calls
     * @param maxConcurrent requests handled at once; more are refused immediately instead of piling up in memory
     */
    public record Endpoint(@DefaultValue("1048576") int maxBodyBytes, @DefaultValue("10s") Duration maxBudget,
                           @DefaultValue("200") int maxConcurrent) {
    }

    /** @param requestsPerMinute limit for callers without their own, per instance; 0 means none */
    public record Security(@DefaultValue List<ApiKey> apiKeys, @DefaultValue("0") int requestsPerMinute) {
    }

    /**
     * @param sha256            hex SHA-256 of the key; the key itself is never configured. Empty switches the entry off
     * @param mayActForUsers    trust this caller to name the end user in {@code x-strutwork-user}
     * @param requestsPerMinute limit for this caller, per instance; 0 means the general limit
     */
    public record ApiKey(String principal, @DefaultValue Set<String> roles, String sha256, @DefaultValue("false") boolean mayActForUsers,
                         @DefaultValue("0") int requestsPerMinute) {
    }

    /** @param rejectMarkup refuse request values that contain active HTML */
    public record Validation(@DefaultValue("true") boolean rejectMarkup) {
    }

    /**
     * @param maskNames    extra field names to hide in logs
     * @param idKey        base64 of 32 bytes; enables opaque public ids
     * @param activeKey    id of the encryption key used for new values; enables field encryption
     * @param keys         encryption key id to base64 of 32 bytes
     */
    public record Obfuscation(@DefaultValue List<String> maskNames, @DefaultValue("4000") int maxLogLength, String idKey,
                              String activeKey, @DefaultValue Map<String, String> keys) {

        @Override
        public String toString() {
            return "Obfuscation[keys hidden]";
        }
    }

    public record Resilience(@DefaultValue Policy defaults, @DefaultValue Map<String, Policy> instances) {
    }

    /** Limits for one dependency. Named after an adapter, a remote, or {@code db.<database>}. */
    public record Policy(@DefaultValue("2s") Duration timeout, @DefaultValue("50") int maxConcurrent,
                         @DefaultValue("250ms") Duration maxWait,
                         @DefaultValue("50") int failureRate, @DefaultValue("20") int window,
                         @DefaultValue("20s") Duration openFor, @DefaultValue("3") int maxAttempts,
                         @DefaultValue("100ms") Duration retryDelay) {
    }

    /** @param encrypt encrypt cached responses with the field encryption key */
    public record Cache(@DefaultValue("memory") Store store, @DefaultValue("67108864") long memoryMaxBytes, String redisUri,
                        @DefaultValue("250ms") Duration redisTimeout, @DefaultValue("false") boolean encrypt) {

        public enum Store { MEMORY, REDIS, NONE }

        @Override
        public String toString() {
            return "Cache[store=" + store + "]";
        }
    }

    /**
     * @param journalDatabase  id of the database that records runs in progress; enables recovery after a crash
     * @param recoveryInterval how often abandoned runs are looked for
     * @param keyRetention     how long a finished request can be repeated with the same idempotency key
     */
    public record Orchestration(@DefaultValue("classpath*:orchestrations/*.xml") String locations,
                                @DefaultValue("10s") Duration compensationBudget, String journalDatabase,
                                @DefaultValue("15s") Duration recoveryInterval,
                                @DefaultValue("24h") Duration keyRetention) {
    }

    /**
     * @param url   base address, for {@code rest}
     * @param stubs classpath or file location of a rule file, for {@code stub}
     */
    public record Adapter(@DefaultValue("rest") Type type, String url, @DefaultValue Map<String, String> headers, String stubs) {

        public enum Type { REST, STUB }

        @Override
        public String toString() {
            return "Adapter[type=" + type + ", url=" + url + "]";
        }
    }

    /**
     * @param plaintext   for {@code grpc} only: connect without TLS
     * @param forwardUser tell the target which end user a call is for; it must allow this application to act for users
     */
    public record Remote(@DefaultValue("rest") String transport, String address, String credential,
                         @DefaultValue("false") boolean plaintext, @DefaultValue("false") boolean forwardUser) {

        @Override
        public String toString() {
            return "Remote[transport=" + transport + ", address=" + address + "]";
        }
    }

    public record Database(String url, String readUrl, String username, String password, @DefaultValue("10") int poolSize,
                           @DefaultValue("1s") Duration connectionTimeout, String migrations) {

        @Override
        public String toString() {
            return "Database[settings hidden]";
        }
    }

    public record Messaging(@DefaultValue("memory") Type type, @DefaultValue List<Binding> bindings,
                            @DefaultValue("10000") int memoryCapacity, @DefaultValue("5") int maxAttempts,
                            @DefaultValue("200ms") Duration retryDelay, @DefaultValue Kafka kafka) {

        public enum Type { MEMORY, KAFKA }
    }

    public record Binding(String topic, String service, @DefaultValue("event-binding") String principal, @DefaultValue Set<String> roles) {
    }

    public record Kafka(String bootstrapServers, String groupId, @DefaultValue("1") int concurrency,
                        @DefaultValue("3s") Duration publishTimeout, @DefaultValue Map<String, String> properties) {

        @Override
        public String toString() {
            return "Kafka[bootstrapServers=" + bootstrapServers + "]";
        }
    }

    public record Grpc(@DefaultValue("false") boolean enabled, @DefaultValue("9090") int port, String certificate, String privateKey) {
    }

    /**
     * Offers services that opted in as tools for agents, at {@code path} on the main port.
     *
     * @param allowedOrigins browser origins that may connect; requests from any other web page are refused
     */
    public record Mcp(@DefaultValue("false") boolean enabled, @DefaultValue("/mcp") String path, @DefaultValue List<String> allowedOrigins) {
    }
}
