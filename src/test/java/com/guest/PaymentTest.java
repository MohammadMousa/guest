package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.Role;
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
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Manual payments, corrections, balances and permissions. */
class PaymentTest extends PaymentTestBase {

    @Test
    void partialAndSeveralPaymentsAddUp() throws Exception {
        assertAccount(60000, 0, 60000);
        assertThat(pay(booking, 15000, "CASH").status()).isEqualTo(201);
        assertThat(pay(booking, 25000, "CARD").status()).isEqualTo(201);
        assertAccount(60000, 40000, 20000);
        assertThat(pay(booking, 20001, "CASH").code()).isEqualTo("AMOUNT_EXCEEDS_BALANCE");
        assertThat(pay(booking, 20000, "BANK_TRANSFER").status()).isEqualTo(201);
        assertAccount(60000, 60000, 0);
        assertThat(pay(booking, 1, "OTHER").code()).isEqualTo("AMOUNT_EXCEEDS_BALANCE");

        var money = get("/api/reservations/" + booking, admin).body().path("money");
        assertThat(money.path("paidMinor").asLong()).isEqualTo(60000);
        assertThat(money.path("balanceMinor").asLong()).isZero();
        var first = account().path("payments").get(0);
        assertThat(first.path("recordedBy").asString()).isEqualTo("Administrator");
        assertThat(first.path("paymentDate").asString()).isEqualTo(today.toString());
    }

    @Test
    void badPaymentsAreRefused() throws Exception {
        assertThat(pay(booking, 0, "CASH").code()).isEqualTo("VALIDATION_FAILED");
        assertThat(pay(booking, -5, "CASH").code()).isEqualTo("VALIDATION_FAILED");
        assertThat(pay(booking, 100, "BITCOIN").status()).isEqualTo(400);
        assertThat(pay(999_999, 100, "CASH").status()).isEqualTo(404);
        var request = payment(100, "CASH");
        request.put("currencyCode", "USD");
        assertThat(post(payments(booking), request, admin).code()).isEqualTo("CURRENCY_CHANGED");
        request = payment(100, "CASH");
        request.put("paymentDate", today.plusDays(1).toString());
        assertThat(post(payments(booking), request, admin).code()).isEqualTo("INVALID_PAYMENT_DATE");
        request.put("paymentDate", today.minusDays(3).toString());
        assertThat(post(payments(booking), request, admin).status()).isEqualTo(201);
        assertThat(count("payments")).isEqualTo(1);
    }

    @Test
    void aRepeatedRequestRecordsTheMoneyOnce() throws Exception {
        var request = payment(10000, "CASH");
        long first = id(post(payments(booking), request, admin));
        assertThat(id(post(payments(booking), request, admin))).isEqualTo(first);
        request.put("amountMinor", 20000);
        assertThat(post(payments(booking), request, admin).code()).isEqualTo("REQUEST_KEY_REUSED");
        assertAccount(60000, 10000, 50000);
    }

    @Test
    void simultaneousPaymentsCannotExceedTheBalance() throws Exception {
        for (int round = 0; round < 8; round++) {
            clearMoney();
            var calls = new ArrayList<Call>();
            for (int i = 0; i < 8; i++) {
                var request = payment(40000, "CASH");
                calls.add(() -> post(payments(booking), request, admin));
            }
            var replies = atOnce(calls);
            assertThat(replies).extracting(Reply::status).containsOnlyOnce(201);
            assertAccount(60000, 40000, 20000);
        }
    }

    @Test
    void aReversalCancelsAMistakeAndHistoryStays() throws Exception {
        long wrong = id(pay(booking, 50000, "CASH"));
        assertThat(post("/api/payments/" + wrong + "/reverse", Map.of("reason", ""), admin).code())
                .isEqualTo("VALIDATION_FAILED");
        var reversal = post("/api/payments/" + wrong + "/reverse", Map.of("reason", "Typed the wrong amount"), admin);
        assertThat(reversal.status()).isEqualTo(201);
        assertThat(reversal.body().path("amountMinor").asLong()).isEqualTo(-50000);
        assertAccount(60000, 0, 60000);
        assertThat(account().path("payments").size()).isEqualTo(2);
        assertThat(account().path("payments").get(0).path("amountMinor").asLong()).isEqualTo(50000);
        assertThat(account().path("payments").get(0).path("reversible").asBoolean()).isFalse();

        assertThat(post("/api/payments/" + wrong + "/reverse", Map.of("reason", "again"), admin).code())
                .isEqualTo("NOT_REVERSIBLE");
        assertThat(post("/api/payments/" + id(reversal) + "/reverse", Map.of("reason", "undo"), admin).code())
                .isEqualTo("NOT_REVERSIBLE");
        assertThat(refund(wrong, 1, null).code()).isEqualTo("AMOUNT_EXCEEDS_PAYMENT");
    }

    @Test
    void refundsNeverExceedWhatIsLeftOfThePayment() throws Exception {
        long paid = id(pay(booking, 30000, "CASH"));
        pay(booking, 30000, "CARD");
        assertThat(refund(paid, 10000, null).status()).isEqualTo(201);
        assertThat(refund(paid, 20001, null).code()).isEqualTo("AMOUNT_EXCEEDS_PAYMENT");
        assertThat(post("/api/payments/" + paid + "/reverse", Map.of("reason", "x"), admin).code())
                .isEqualTo("NOT_REVERSIBLE");
        assertThat(refund(paid, 20000, null).status()).isEqualTo(201);
        assertAccount(60000, 30000, 30000);
    }

    @Test
    void simultaneousRefundsCannotReturnTheSameMoneyTwice() throws Exception {
        for (int round = 0; round < 8; round++) {
            clearMoney();
            long paid = id(pay(booking, 30000, "CASH"));
            var replies = atOnce(List.of(() -> refund(paid, 30000, null), () -> refund(paid, 30000, null),
                    () -> post("/api/payments/" + paid + "/reverse", Map.of("reason", "x"), admin)));
            assertThat(replies).extracting(Reply::status).containsOnlyOnce(201);
            assertAccount(60000, 0, 60000);
        }
    }

    @Test
    void thereIsNoWayToEditOrDeleteAPayment() throws Exception {
        long paid = id(pay(booking, 100, "CASH"));
        assertThat(put("/api/payments/" + paid, Map.of("amountMinor", 1), admin).status()).isIn(404, 405);
        assertThat(send(request("/api/payments/" + paid, admin).DELETE()).status()).isIn(404, 405);
        assertAccount(60000, 100, 59900);
    }

    @Test
    void onlyAnAdminReversesOrRefundsAndViewersSeeNoMoney() throws Exception {
        long paid = id(pay(booking, 100, "CASH"));
        String reception = staff("reception", Role.RECEPTIONIST);
        String viewer = staff("viewer", Role.VIEWER);

        assertThat(post(payments(booking), payment(100, "CASH"), reception).status()).isEqualTo(201);
        assertThat(get(payments(booking), reception).status()).isEqualTo(200);
        assertThat(post("/api/payments/" + paid + "/reverse", Map.of("reason", "x"), reception).status())
                .isEqualTo(403);
        assertThat(post("/api/payments/" + paid + "/refund", refundBody(100, null), reception).status())
                .isEqualTo(403);
        assertThat(put("/api/payment-gateways/STRIPE", Map.of("enabled", true), reception).status()).isEqualTo(403);

        for (String path : List.of(payments(booking), "/api/payments", "/api/payment-gateways")) {
            assertThat(get(path, viewer).status()).as(path).isEqualTo(403);
        }
        assertThat(post(payments(booking), payment(100, "CASH"), viewer).status()).isEqualTo(403);
        assertThat(post("/api/reservations/" + booking + "/payment-links", link("STRIPE", 100), viewer).status())
                .isEqualTo(403);
    }

    @Test
    void cancellingMakesPaymentsARefundDue() throws Exception {
        pay(booking, 25000, "CASH");
        assertThat(post("/api/reservations/" + booking + "/cancel", Map.of("version", 0), admin).status())
                .isEqualTo(200);
        assertAccount(0, 25000, -25000);
        assertThat(pay(booking, 1, "CASH").code()).isEqualTo("AMOUNT_EXCEEDS_BALANCE");
        refund(account().path("payments").get(0).path("id").asLong(), 25000, null);
        assertAccount(0, 0, 0);
    }

    @Test
    void checkOutAllowsABalanceButOnlyTheOneStaffConfirmed() throws Exception {
        post("/api/reservations/" + booking + "/check-in", Map.of("version", 0), admin);
        var quote = get("/api/reservations/" + booking + "/check-out", admin).body();
        assertThat(quote.path("finalTotalMinor").asLong()).isEqualTo(20000);
        assertThat(quote.path("balanceMinor").asLong()).isEqualTo(20000);

        pay(booking, 5000, "CASH"); // arrives while the confirmation is on screen
        var stale = Map.of("version", 1, "expectedTotalMinor", 20000, "expectedBalanceMinor", 20000);
        assertThat(post("/api/reservations/" + booking + "/check-out", stale, admin).code())
                .isEqualTo("CHARGE_CHANGED");
        var fresh = Map.of("version", 1, "expectedTotalMinor", 20000, "expectedBalanceMinor", 15000);
        assertThat(post("/api/reservations/" + booking + "/check-out", fresh, admin).status()).isEqualTo(200);

        // The charge is now the final one, and the rest can still be collected.
        assertAccount(20000, 5000, 15000);
        assertThat(pay(booking, 15001, "CASH").code()).isEqualTo("AMOUNT_EXCEEDS_BALANCE");
        assertThat(pay(booking, 15000, "CASH").status()).isEqualTo(201);
    }

    @Test
    void anEarlyDepartureCanLeaveMoneyOwedBack() throws Exception {
        pay(booking, 60000, "CARD");
        post("/api/reservations/" + booking + "/check-in", Map.of("version", 0), admin);
        var body = Map.of("version", 1, "expectedTotalMinor", 20000, "expectedBalanceMinor", -40000);
        assertThat(post("/api/reservations/" + booking + "/check-out", body, admin).status()).isEqualTo(200);
        assertAccount(20000, 60000, -40000);
    }

    @Test
    void thePaymentListFiltersByDateAndMethodAndTotalsEachKind() throws Exception {
        long cash = id(pay(booking, 10000, "CASH"));
        long mistake = id(pay(booking, 7000, "CARD"));
        post("/api/payments/" + mistake + "/reverse", Map.of("reason", "x"), admin);
        refund(cash, 3000, null);
        var old = payment(500, "CASH");
        old.put("paymentDate", today.minusDays(10).toString());
        post(payments(booking), old, admin);

        var all = get("/api/payments", admin).body();
        assertThat(all.path("total").asLong()).isEqualTo(5);
        assertThat(all.path("receivedMinor").asLong()).isEqualTo(17500);
        assertThat(all.path("refundedMinor").asLong()).isEqualTo(3000);
        assertThat(all.path("reversedMinor").asLong()).isEqualTo(7000);
        var recent = get("/api/payments?from=" + today + "&to=" + today + "&method=CASH", admin).body();
        assertThat(recent.path("total").asLong()).isEqualTo(2);
        assertThat(recent.path("receivedMinor").asLong()).isEqualTo(10000);
    }

    private void assertAccount(long charge, long paid, long balance) throws Exception {
        JsonNode account = account();
        assertThat(List.of("chargeMinor", "paidMinor", "balanceMinor"))
                .extracting(k -> account.path(k).asLong())
                .containsExactly(charge, paid, balance);
    }
}
