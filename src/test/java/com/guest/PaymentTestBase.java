package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import tools.jackson.databind.JsonNode;

/** A room booked from today for three nights at 200.00, and helpers for money. */
abstract class PaymentTestBase extends IntegrationTest {
    final LocalDate today = LocalDate.now(ZoneId.of("Asia/Riyadh"));
    String admin;
    long booking;

    @BeforeEach
    void booking() throws Exception {
        FakeGateways.reset();
        admin = admin();
        long type = id(post("/api/room-types", Map.of("nameEn", "Double"), admin));
        long room = id(post("/api/rooms", Map.of("roomNumber", "101", "roomTypeId", type, "capacity", 2,
                "defaultPriceMinor", 20000, "currencyCode", "SAR"), admin));
        long guest = id(post("/api/guests", Map.of("fullName", "Lina Haddad", "phone", "0501234567"), admin));
        booking = id(post("/api/reservations", Map.of("guestId", guest, "roomId", room, "checkIn", today.toString(),
                "checkOut", today.plusDays(3).toString(), "nightlyRateMinor", 20000, "currencyCode", "SAR"), admin));
    }

    @FunctionalInterface
    interface Call {
        Reply run() throws Exception;
    }

    List<Reply> atOnce(List<Call> calls) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<Reply>> futures = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.run();
            })).toList();
            start.countDown();
            var replies = new ArrayList<Reply>();
            for (var future : futures) replies.add(future.get());
            return replies;
        }
    }

    static long id(Reply reply) {
        assertThat(reply.status()).as(reply.raw()).isBetween(200, 201);
        return reply.body().path("id").asLong();
    }

    static String payments(long reservation) {
        return "/api/reservations/" + reservation + "/payments";
    }

    static Map<String, Object> payment(long amount, String method) {
        return new HashMap<>(Map.of("amountMinor", amount, "currencyCode", "SAR", "method", method,
                "requestKey", UUID.randomUUID().toString()));
    }

    Reply pay(long reservation, long amount, String method) throws Exception {
        return post(payments(reservation), payment(amount, method), admin);
    }

    static Map<String, Object> refundBody(long amount, String reference) {
        var body = payment(amount, "CASH");
        body.put("reason", "Guest asked");
        if (reference != null) body.put("reference", reference);
        return body;
    }

    Reply refund(long paymentId, long amount, String reference) throws Exception {
        return post("/api/payments/" + paymentId + "/refund", refundBody(amount, reference), admin);
    }

    static Map<String, Object> link(String provider, long amount) {
        return Map.of("provider", provider, "amountMinor", amount, "currencyCode", "SAR");
    }

    JsonNode account() throws Exception {
        return get(payments(booking), admin).body();
    }

    long count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    void clearMoney() {
        jdbc.sql("DELETE FROM payment_links").update();
        jdbc.sql("DELETE FROM payments WHERE corrects_id IS NOT NULL").update();
        jdbc.sql("DELETE FROM payments").update();
        FakeGateways.reset();
    }
}
