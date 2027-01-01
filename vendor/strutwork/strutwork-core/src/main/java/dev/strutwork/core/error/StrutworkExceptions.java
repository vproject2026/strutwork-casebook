package dev.strutwork.core.error;

import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;

public final class StrutworkExceptions {

    private StrutworkExceptions() {
    }

    /** Keeps framework failures as they are and hides the detail of everything else. */
    public static StrutworkException from(Throwable failure) {
        return failure instanceof StrutworkException known ? known
                : new SystemException(Outcome.SYSTEM_ERROR, "SYSTEM_ERROR", "The service could not complete the request", failure);
    }

    /** Rebuilds the failure reported by another service so callers handle local and remote failures alike. */
    public static StrutworkException fromResponse(ServiceResponse<?> response) {
        Outcome status = response.status();
        return status.isSystemFailure()
                ? new SystemException(status, response.head().code(), response.head().message(), null)
                : new BusinessException(status, response.head().code(), response.head().message());
    }

    public static <T> ServiceResponse<T> toResponse(String serviceId, String traceId, Throwable failure) {
        StrutworkException e = from(failure);
        return ServiceResponse.failure(serviceId, traceId, e.status(), e.code(), e.getMessage());
    }
}
