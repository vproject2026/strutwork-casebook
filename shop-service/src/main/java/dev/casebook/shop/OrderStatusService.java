package dev.casebook.shop;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.data.DatabaseRegistry;
import dev.strutwork.data.QueryService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What the order system knows. "Not found" is an answer, not an error: the caller must be able to tell it apart from an outage. */
@Component
class OrderStatusService extends QueryService<OrderStatusService.Query, OrderStatusService.Status> {

    record Query(String reference) {
    }

    record Status(boolean found, String status, Long amountCents) {
    }

    private final Outages outages;

    OrderStatusService(DatabaseRegistry databases, ResilienceGuard guard, Outages outages) {
        super(ServiceDescriptor.of("order.status", Query.class, Status.class).exposed().roles("SHOP_READ")
                .schema("schemas/reference.json").readOnly().build(), databases, guard, "shop");
        this.outages = outages;
    }

    @Override
    protected Status withDatabase(JdbcClient db, Query query, ExecutionContext context) {
        outages.check("order");
        return db.sql("select status, amount_cents from orders where reference = ?").param(query.reference())
                .query((row, n) -> new Status(true, row.getString(1), row.getLong(2)))
                .optional().orElse(new Status(false, null, null));
    }
}
