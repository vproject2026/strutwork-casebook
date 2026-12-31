package dev.strutwork.core.error;

import dev.strutwork.core.model.Outcome;

/** The platform or a dependency failed. Counts against circuit breakers and allows a stale cached response. */
public class SystemException extends StrutworkException {

    public SystemException(Outcome status, String code, String message, Throwable cause) {
        super(status, code, message, cause);
        if (!status.isSystemFailure()) {
            throw new IllegalArgumentException(status + " is not a system status");
        }
    }
}
