package dev.strutwork.core.error;

import dev.strutwork.core.model.Outcome;

/** The request was understood and rejected. Never retried and never counted against a circuit breaker. */
public class BusinessException extends StrutworkException {

    public BusinessException(String code, String message) {
        this(Outcome.BUSINESS_RULE, code, message);
    }

    public BusinessException(Outcome status, String code, String message) {
        super(status, code, message, null);
        if (status.isSystemFailure() || status.isSuccess()) {
            throw new IllegalArgumentException(status + " is not a business status");
        }
    }

    public static BusinessException invalid(String message) {
        return new BusinessException(Outcome.INVALID_REQUEST, "INVALID_REQUEST", message);
    }

    public static BusinessException notFound(String code, String message) {
        return new BusinessException(Outcome.NOT_FOUND, code, message);
    }
}
