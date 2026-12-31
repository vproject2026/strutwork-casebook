package dev.casebook.shop;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.data.DatabaseRegistry;
import dev.strutwork.data.QueryService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What the stock system knows. "Not found" is an answer, not an error: the caller must be able to tell it apart from an outage. */
@Component
class StockReservationService extends QueryService<StockReservationService.Query, StockReservationService.Status> {

    record Query(String reference) {
    }

    record Status(boolean found, String status, String sku, Long quantity) {
    }

    private final Outages outages;

    StockReservationService(DatabaseRegistry databases, ResilienceGuard guard, Outages outages) {
        super(ServiceDescriptor.of("stock.reservation", Query.class, Status.class).exposed().roles("SHOP_READ")
                .schema("schemas/reference.json").readOnly().build(), databases, guard, "shop");
        this.outages = outages;
    }

    @Override
    protected Status withDatabase(JdbcClient db, Query query, ExecutionContext context) {
        outages.check("stock");
        return db.sql("select status, sku, quantity from reservations where reference = ?").param(query.reference())
                .query((row, n) -> new Status(true, row.getString(1), row.getString(2), row.getLong(3)))
                .optional().orElse(new Status(false, null, null, null));
    }
}
