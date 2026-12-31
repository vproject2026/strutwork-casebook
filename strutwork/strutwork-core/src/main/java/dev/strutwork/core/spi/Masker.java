package dev.strutwork.core.spi;

/** Renders any value as text that is safe to log. */
@FunctionalInterface
public interface Masker {

    String mask(Object value);
}
