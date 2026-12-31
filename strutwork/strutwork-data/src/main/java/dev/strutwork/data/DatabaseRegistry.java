package dev.strutwork.data;

import java.util.Collection;
import java.util.Map;

/** Finds a database by the id used in configuration. */
public final class DatabaseRegistry implements AutoCloseable {

    private final Map<String, Database> adapters;

    public DatabaseRegistry(Map<String, Database> adapters) {
        this.adapters = Map.copyOf(adapters);
    }

    public Database get(String databaseId) {
        Database adapter = adapters.get(databaseId);
        if (adapter == null) {
            throw new IllegalStateException("Database is not configured: " + databaseId);
        }
        return adapter;
    }

    public Map<String, Database> all() {
        return adapters;
    }

    @Override
    public void close() {
        Collection<Database> all = adapters.values();
        all.forEach(Database::close);
    }
}
