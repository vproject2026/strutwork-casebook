package dev.strutwork.core.spi;

/** Header names shared by the REST and gRPC transports and their clients. */
public final class TransportHeaders {

    public static final String API_KEY = "x-api-key";
    public static final String TRACE_ID = "x-trace-id";
    public static final String REFRESH = "x-strutwork-refresh";
    public static final String BUDGET_MS = "x-strutwork-budget-ms";

    public static final String IDEMPOTENCY_KEY = "idempotency-key";
    /** End user the calling application acts for. Accepted only from callers trusted to say so. */
    public static final String ON_BEHALF_OF = "x-strutwork-user";

    private TransportHeaders() {
    }
}
