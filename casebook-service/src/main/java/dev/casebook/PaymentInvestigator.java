package dev.casebook;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Compares money with the order. */
@Component
class PaymentInvestigator implements Investigator {

    private static final Set<Source> BASIS = Set.of(Source.ORDER, Source.PAYMENT);

    @Override
    public List<Finding> examine(Evidence evidence) {
        boolean placed = evidence.has(Source.ORDER, "PLACED");
        boolean captured = evidence.has(Source.PAYMENT, "CAPTURED");
        long ordered = evidence.amountCents(Source.ORDER);
        long paid = evidence.amountCents(Source.PAYMENT);
        List<Finding> findings = new ArrayList<>();
        if (captured && !placed) {
            findings.add(new Finding("CHARGED_WITHOUT_ORDER", BASIS,
                    "The customer paid " + money(paid) + ", but " + evidence.say(Source.ORDER) + ".",
                    "Refund " + money(paid) + ", or restore the order if the customer still wants it."));
        }
        if (placed && !captured) {
            findings.add(new Finding("ORDER_WITHOUT_PAYMENT", BASIS,
                    "The order is placed, but " + evidence.say(Source.PAYMENT) + ".",
                    "Hold the shipment. Collect " + money(ordered) + " or cancel the order."));
        }
        if (placed && captured && ordered != paid) {
            findings.add(new Finding("AMOUNT_MISMATCH", BASIS,
                    "The order is for " + money(ordered) + ", but " + money(paid) + " was captured.",
                    (paid < ordered ? "Collect the missing " : "Refund the extra ") + money(Math.abs(ordered - paid)) + "."));
        }
        return findings;
    }

    private static String money(long cents) {
        return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
    }
}
