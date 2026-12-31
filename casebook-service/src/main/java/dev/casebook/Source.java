package dev.casebook;

/** A system that knows part of the truth about an order. */
enum Source {

    ORDER("order", "order.status"),
    PAYMENT("payment", "payment.status"),
    STOCK("stock", "stock.reservation");

    private final String id;
    private final String service;

    Source(String id, String service) {
        this.id = id;
        this.service = service;
    }

    String id() {
        return id;
    }

    String service() {
        return service;
    }
}
