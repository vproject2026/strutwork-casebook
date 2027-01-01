package dev.strutwork.core.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a value that must be masked whenever it is written to a log. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
public @interface Sensitive {

    Style value() default Style.FULL;

    enum Style {
        /** Replaces the whole value. */
        FULL,
        /** Keeps the last four characters. */
        LAST4,
        /** Keeps the first character and the domain. */
        EMAIL
    }
}
