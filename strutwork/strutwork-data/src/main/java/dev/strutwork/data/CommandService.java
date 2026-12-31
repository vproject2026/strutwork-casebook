package dev.strutwork.data;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.core.spi.ResilienceGuard.CallMode;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Family for changes. The whole of {@code withDatabase} is one transaction and is attempted once. */
public abstract class CommandService<I, O> extends StrutService<I, O> {

    private final Database database;
    private final ResilienceGuard guard;
    private final String guardName;

    protected CommandService(ServiceDescriptor<I, O> descriptor, DatabaseRegistry databases, ResilienceGuard guard, String databaseId) {
        super(descriptor);
        this.database = databases.get(databaseId);
        this.guard = guard;
        this.guardName = "db." + databaseId;
    }

    protected abstract O withDatabase(JdbcClient db, I request, ExecutionContext context);

    @Override
    public final O invoke(I request, ExecutionContext context) {
        return guard.call(guardName, CallMode.CALLER_THREAD, context,
                () -> database.write(context, db -> withDatabase(db, request, context)));
    }
}
