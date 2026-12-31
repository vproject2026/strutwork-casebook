package dev.casebook;

import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Compares reserved goods with the order. */
@Component
class StockInvestigator implements Investigator {

    private static final Set<Source> BASIS = Set.of(Source.ORDER, Source.STOCK);

    @Override
    public List<Finding> examine(Evidence evidence) {
        boolean placed = evidence.has(Source.ORDER, "PLACED");
        boolean reserved = evidence.has(Source.STOCK, "RESERVED");
        if (reserved && !placed) {
            return List.of(new Finding("STOCK_LEAK", BASIS, "Stock is still reserved, but " + evidence.say(Source.ORDER) + ".",
                    "Release the reservation so the goods can be sold."));
        }
        if (placed && !reserved) {
            return List.of(new Finding("ORDER_WITHOUT_STOCK", BASIS, "The order is placed, but " + evidence.say(Source.STOCK) + ".",
                    "Reserve the goods again before promising a delivery date."));
        }
        return List.of();
    }
}
