package dev.casebook.shop;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.data.CommandService;
import dev.strutwork.data.DatabaseRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Plays the person who corrects (or breaks) the source systems. Casebook itself never changes them. */
@Component
@Profile("demo")
class ChangeService extends CommandService<ChangeService.Request, ChangeService.Done> {

    enum Action { FIX, REFUND, RESET }

    record Request(String reference, Action action) {
    }

    record Done(String reference, Action action) {
    }

    ChangeService(DatabaseRegistry databases, ResilienceGuard guard) {
        super(ServiceDescriptor.of("demo.change", Request.class, Done.class).exposed().roles("DEMO")
                .schema("schemas/change.json").build(), databases, guard, "shop");
    }

    @Override
    protected Done withDatabase(JdbcClient db, Request request, ExecutionContext context) {
        String reference = request.reference();
        switch (request.action()) {
            case RESET -> DemoData.reset(db, reference);
            case REFUND -> db.sql("update payments set status = 'REFUNDED' where reference = ?").param(reference).update();
            case FIX -> {
                boolean placed = db.sql("select count(*) from orders where reference = ? and status = 'PLACED'")
                        .param(reference).query(Long.class).single() > 0;
                if (placed) {
                    db.sql("""
                            update payments set status = 'CAPTURED',
                                amount_cents = (select amount_cents from orders where orders.reference = payments.reference)
                            where reference = ?""").param(reference).update();
                    db.sql("update reservations set status = 'RESERVED' where reference = ?").param(reference).update();
                } else {
                    db.sql("update payments set status = 'REFUNDED' where reference = ? and status = 'CAPTURED'").param(reference).update();
                    db.sql("update reservations set status = 'RELEASED' where reference = ?").param(reference).update();
                }
            }
        }
        return new Done(reference, request.action());
    }
}
