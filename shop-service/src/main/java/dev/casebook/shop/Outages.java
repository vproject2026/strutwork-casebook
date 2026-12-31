package dev.casebook.shop;

import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.model.Outcome;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Lets the demo switch one of the three systems off. */
@Component
class Outages {

    private final Set<String> down = ConcurrentHashMap.newKeySet();

    void set(String source, boolean isDown) {
        if (isDown) {
            down.add(source);
        } else {
            down.remove(source);
        }
    }

    void check(String source) {
        if (down.contains(source)) {
            throw new SystemException(Outcome.DOWNSTREAM_ERROR, "SOURCE_DOWN", "The " + source + " system is not available", null);
        }
    }
}
