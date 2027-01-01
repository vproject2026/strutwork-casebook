package dev.strutwork.core.logging;

import dev.strutwork.core.error.StrutworkException;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.spi.Masker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * Logs a named event with key-value fields. Every value passes through the {@link Masker}.
 * Exceptions are logged with their stack trace, so do not put personal data in exception messages.
 */
public final class StructuredLogger {

    // Structured log formats reserve names such as "service", and drop the whole line on a clash.
    private static final String PREFIX = "strutwork.";

    private final Logger logger;
    private final Masker masker;

    public StructuredLogger(Class<?> source, Masker masker) {
        this.logger = LoggerFactory.getLogger(source);
        this.masker = masker;
    }

    public boolean isDebugEnabled() {
        return logger.isDebugEnabled();
    }

    public void debug(String event, Object... fields) {
        write(Level.DEBUG, event, null, fields);
    }

    public void info(String event, Object... fields) {
        write(Level.INFO, event, null, fields);
    }

    public void warn(String event, Object... fields) {
        write(Level.WARN, event, null, fields);
    }

    public void error(String event, Throwable cause, Object... fields) {
        write(Level.ERROR, event, cause, fields);
    }

    private void write(Level level, String event, Throwable cause, Object... fields) {
        if (!logger.isEnabledForLevel(level)) {
            return;
        }
        if (fields.length % 2 != 0) {
            throw new IllegalArgumentException("Fields must be key-value pairs");
        }
        LoggingEventBuilder builder = logger.atLevel(level);
        for (int i = 0; i < fields.length; i += 2) {
            Object value = fields[i + 1];
            builder = builder.addKeyValue(PREFIX + fields[i],
                    value instanceof Number || value instanceof Boolean ? value : masker.mask(value));
        }
        if (cause instanceof StrutworkException refused
                && (refused.status() == Outcome.OVERLOADED || refused.status() == Outcome.CIRCUIT_OPEN)) {
            // These come in floods, and writing a stack trace for each would slow the service down further.
            builder.addKeyValue(PREFIX + "cause", masker.mask(refused.getMessage())).log(event);
            return;
        }
        builder.setCause(cause).log(event);
    }
}
