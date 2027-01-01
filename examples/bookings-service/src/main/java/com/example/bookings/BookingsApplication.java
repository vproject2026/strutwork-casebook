package com.example.bookings;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A hotel's booking and invoice endpoints, in the style of any Spring Boot service. */
@SpringBootApplication
@RestController
public class BookingsApplication {

    record Booking(String id, String guest, String state, Price price) {
    }

    record Price(BigDecimal total, String currency) {
    }

    record Invoice(String number, String bookingId, String state, BigDecimal amount) {
    }

    private static final Map<String, Booking> BOOKINGS = Map.of(
            "bk-1", new Booking("bk-1", "Asha", "CONFIRMED", new Price(new BigDecimal("4200.00"), "INR")),
            "bk-2", new Booking("bk-2", "Ravi", "CONFIRMED", new Price(new BigDecimal("6100.00"), "INR")),
            "bk-3", new Booking("bk-3", "Meera", "CANCELLED", new Price(new BigDecimal("3500.00"), "INR")));
    private static final List<Invoice> INVOICES = List.of(
            new Invoice("INV-71", "bk-1", "PAID", new BigDecimal("4200.00")),
            new Invoice("INV-73", "bk-3", "PAID", new BigDecimal("3500.00")));

    public static void main(String[] args) {
        SpringApplication.run(BookingsApplication.class, args);
    }

    @GetMapping("/bookings/{id}")
    ResponseEntity<?> booking(@PathVariable String id) {
        Booking booking = BOOKINGS.get(id);
        return booking == null ? ResponseEntity.status(404).body(Map.of("error", "BOOKING_NOT_FOUND")) : ResponseEntity.ok(booking);
    }

    @GetMapping("/invoices")
    List<Invoice> invoices(@RequestParam String bookingId) {
        return INVOICES.stream().filter(invoice -> invoice.bookingId().equals(bookingId)).toList();
    }
}
