package dev.strutwork.core.error;

import dev.strutwork.core.model.Outcome;
import java.util.Objects;

/** Base for failures whose code and message may be returned to the caller. */
public abstract class StrutworkException extends RuntimeException {

    private final Outcome status;
    private final String code;

    protected StrutworkException(Outcome status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = Objects.requireNonNull(status);
        this.code = Objects.requireNonNull(code);
    }

    public Outcome status() {
        return status;
    }

    public String code() {
        return code;
    }
}
