package dev.casebook.shop;

import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Principal;
import dev.strutwork.data.DatabaseRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Four orders: one healthy and three broken in the ways that partial failures usually break them. */
@Component
@Profile("demo")
class DemoData implements ApplicationRunner {

    /** A null status means that system has never heard of the order. */
    private record Row(String reference, String order, long orderCents, String payment, long paymentCents, String stock) {
    }

    private static final List<Row> ROWS = List.of(
            new Row("ORD-1001", "PLACED", 450000, "CAPTURED", 450000, "RESERVED"),
            new Row("ORD-1002", null, 0, "CAPTURED", 299900, "RELEASED"),
            new Row("ORD-1003", "CANCELLED", 150000, "VOIDED", 150000, "RESERVED"),
            new Row("ORD-1004", "PLACED", 150000, "CAPTURED", 105000, "RESERVED"));

    private final DatabaseRegistry databases;

    DemoData(DatabaseRegistry databases) {
        this.databases = databases;
    }

    @Override
    public void run(ApplicationArguments args) {
        ExecutionContext startup = ExecutionContext.of("demo-data", new Principal("demo-data", Set.of()), "startup", Duration.ofSeconds(10));
        databases.get("shop").write(startup, db -> {
            ROWS.forEach(row -> write(db, row));
            return null;
        });
    }

    static void reset(JdbcClient db, String reference) {
        ROWS.stream().filter(row -> row.reference().equals(reference)).forEach(row -> write(db, row));
    }

    private static void write(JdbcClient db, Row row) {
        for (String table : List.of("orders", "payments", "reservations")) {
            db.sql("delete from " + table + " where reference = ?").param(row.reference()).update();
        }
        if (row.order() != null) {
            db.sql("insert into orders values (?, ?, ?)").params(row.reference(), row.order(), row.orderCents()).update();
        }
        if (row.payment() != null) {
            db.sql("insert into payments values (?, ?, ?)").params(row.reference(), row.payment(), row.paymentCents()).update();
        }
        if (row.stock() != null) {
            db.sql("insert into reservations values (?, ?, 'KEYBOARD-1', 1)").params(row.reference(), row.stock()).update();
        }
    }
}
