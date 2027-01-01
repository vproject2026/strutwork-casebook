package dev.strutwork.core.model;

/**
 * Outcome of a service call, independent of any transport.
 * Codes 90-99 are system failures: they trip circuit breakers (except OVERLOADED) and allow a stale cached response.
 */
public enum Outcome {
    SUCCESS(0),
    INVALID_REQUEST(40),
    UNAUTHENTICATED(41),
    /** The caller used up its own allowance. Nothing was done. */
    RATE_LIMITED(42),
    FORBIDDEN(43),
    NOT_FOUND(44),
    BUSINESS_RULE(49),
    SYSTEM_ERROR(90),
    TIMEOUT(91),
    CIRCUIT_OPEN(92),
    OVERLOADED(93),
    DOWNSTREAM_ERROR(94);

    private final int code;

    Outcome(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public boolean isSuccess() {
        return this == SUCCESS;
    }

    public boolean isSystemFailure() {
        return code >= 90;
    }

    public static Outcome fromCode(int code) {
        for (Outcome status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return SYSTEM_ERROR;
    }
}
