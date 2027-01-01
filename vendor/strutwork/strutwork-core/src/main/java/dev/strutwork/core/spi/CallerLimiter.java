package dev.strutwork.core.spi;

import dev.strutwork.core.model.Principal;

/** Decides whether a caller may make one more request now. Replace this bean to share limits between instances. */
@FunctionalInterface
public interface CallerLimiter {

    boolean tryAcquire(Principal caller);
}
