package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** Payment links against fake gateways. The scheduler is off; tests ask for checks themselves. */
class OnlinePaymentTest extends PaymentTestBase {
    @Autowired ApplicationContext context;

    @BeforeEach
    void switchOn() throws Exception {
        for (String provider : List.of("STRIPE", "MYFATOORAH")) {
            assertThat(put("/api/payment-gateways/" + provider, Map.of("enabled", true), admin).status())
                    .isEqualTo(200);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"STRIPE", "MYFATOORAH"})
    void moneyCountsOnlyAfterTheGatewayConfirmsItAndOnlyOnce(String provider) throws Exception {
        var created = createLink(provider, 25000);
        assertThat(created.status()).as(created.raw()).isEqualTo(201);
        assertThat(created.body().path("status").asString()).isEqualTo("PENDING");
        assertThat(created.body().path("url").asString()).startsWith("https://");
        assertThat(created.raw()).doesNotContain("fake-token", "sk_test", "GUEST-");
        long link = id(created);

        assertThat(check(link)).isEqualTo("PENDING");
        assertThat(paid()).isZero();

        FakeGateways.only().paid = true;
        assertThat(check(link)).isEqualTo("PAID");
        assertThat(paid()).isEqualTo(25000);
        assertThat(check(link)).isEqualTo("PAID");
        scheduledPass();
        assertThat(count("payments")).isEqualTo(1);

        var payment = account().path("payments").get(0);
        assertThat(payment.path("source").asString()).isEqualTo(provider);
        assertThat(payment.path("method").asString()).isEqualTo("CARD");
        assertThat(payment.path("reference").asString()).isEqualTo(FakeGateways.only().reference);
        assertThat(payment.path("reversible").asBoolean()).isFalse();
    }

    @Test
    void stripeReceivesTheAmountInMinorUnitsWithTheLanReturnAddress() throws Exception {
        createLink("STRIPE", 25050);
        var call = FakeGateways.CALLS.get(0);
        String body = URLDecoder.decode(call.body(), StandardCharsets.UTF_8);
        assertThat(body).contains("line_items[0][price_data][unit_amount]=25050",
                "line_items[0][price_data][currency]=sar",
                "success_url=http://192.168.1.50:8085/pay/return",
                "cancel_url=http://192.168.1.50:8085/pay/cancelled", "expires_at=");
        assertThat(body).doesNotContain("Lina", "0501234567");
        assertThat(call.authorization()).isEqualTo("Bearer sk_test_fake");
        assertThat(call.idempotencyKey()).startsWith("GUEST-");
    }

    @Test
    void myFatoorahReceivesADecimalAmountAndNoGuestDetails() throws Exception {
        createLink("MYFATOORAH", 25050);
        var call = FakeGateways.CALLS.get(0);
        assertThat(call.path()).isEqualTo("/v2/ExecutePayment");
        assertThat(call.body()).contains("\"InvoiceValue\":250.50", "\"DisplayCurrencyIso\":\"SAR\"",
                        "\"PaymentMethodId\":2", "http://192.168.1.50:8085/pay/return")
                .doesNotContain("Lina", "0501234567");
    }

    @Test
    void aPaymentThatDoesNotMatchIsHeldForReview() throws Exception {
        List<Consumer<FakeGateways.Remote>> tampering = List.of(
                r -> r.amount = "100",
                r -> r.currency = "usd",
                r -> r.merchantReference = "GUEST-someone-else");
        for (var change : tampering) {
            clearMoney();
            long link = id(createLink("STRIPE", 25000));
            change.accept(FakeGateways.only());
            FakeGateways.only().paid = true;
            assertThat(check(link)).isEqualTo("NEEDS_REVIEW");
            assertThat(count("payments")).isZero();
        }
    }

    @Test
    void myFatoorahAmountsMustMatchExactly() throws Exception {
        for (String wrong : List.of("249.99", "250.001", "25000")) {
            clearMoney();
            long link = id(createLink("MYFATOORAH", 25000));
            FakeGateways.only().amount = wrong;
            FakeGateways.only().paid = true;
            assertThat(check(link)).as(wrong).isEqualTo("NEEDS_REVIEW");
            assertThat(count("payments")).isZero();
        }
    }

    @Test
    void anUnreachableGatewayChangesNothing() throws Exception {
        long link = id(createLink("STRIPE", 25000));
        FakeGateways.down = true;
        assertThat(check(link)).isEqualTo("PENDING");
        FakeGateways.down = false;
        FakeGateways.only().paid = true;
        assertThat(check(link)).isEqualTo("PAID");
    }

    @Test
    void aFailedCreationLeavesNoOpenLink() throws Exception {
        FakeGateways.down = true;
        assertThat(createLink("STRIPE", 25000).code()).isEqualTo("GATEWAY_ERROR");
        assertThat(account().path("links").get(0).path("status").asString()).isEqualTo("FAILED");
        FakeGateways.down = false;
        assertThat(createLink("STRIPE", 25000).status()).isEqualTo(201);
    }

    @Test
    void anOpenLinkBlocksASecondLinkCashAndCancellation() throws Exception {
        createLink("STRIPE", 25000);
        assertThat(createLink("MYFATOORAH", 100).code()).isEqualTo("PAYMENT_LINK_OPEN");
        assertThat(pay(booking, 100, "CASH").code()).isEqualTo("PAYMENT_LINK_OPEN");
        assertThat(post("/api/reservations/" + booking + "/cancel", Map.of("version", 0), admin).code())
                .isEqualTo("PAYMENT_LINK_OPEN");
    }

    @Test
    void simultaneousRequestsMakeOnlyOneLink() throws Exception {
        for (int round = 0; round < 6; round++) {
            clearMoney();
            FakeGateways.delayMillis = 100;
            var calls = new ArrayList<Call>();
            for (int i = 0; i < 6; i++) calls.add(() -> createLink("STRIPE", 25000));
            var replies = atOnce(calls);
            assertThat(replies).extracting(Reply::status).containsOnlyOnce(201);
            assertThat(FakeGateways.LINKS).hasSize(1);
        }
    }

    @Test
    void simultaneousChecksRecordThePaymentOnce() throws Exception {
        for (int round = 0; round < 6; round++) {
            clearMoney();
            long link = id(createLink("STRIPE", 25000));
            FakeGateways.only().paid = true;
            var calls = new ArrayList<Call>();
            for (int i = 0; i < 6; i++) calls.add(() -> post("/api/payment-links/" + link + "/check", "", admin));
            assertThat(atOnce(calls)).extracting(Reply::status).containsOnly(200);
            assertThat(count("payments")).isEqualTo(1);
        }
    }

    @Test
    void cancellingAStripeLinkClosesItAtTheGateway() throws Exception {
        long link = id(createLink("STRIPE", 25000));
        var cancelled = post("/api/payment-links/" + link + "/cancel", "", admin).body();
        assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelled.path("stillPayable").asBoolean()).isFalse();
        assertThat(cancelled.path("url").isNull()).isTrue();
        assertThat(FakeGateways.only().status).isEqualTo("expired");
        assertThat(pay(booking, 100, "CASH").status()).isEqualTo(201);
    }

    @Test
    void cancellingALinkThatWasJustPaidRecordsThePayment() throws Exception {
        long link = id(createLink("STRIPE", 25000));
        FakeGateways.only().paid = true;
        assertThat(post("/api/payment-links/" + link + "/cancel", "", admin).body().path("status").asString())
                .isEqualTo("PAID");
        assertThat(paid()).isEqualTo(25000);
    }

    @Test
    void moneyArrivingOnACancelledLinkIsStillRecordedEvenIfItOverpays() throws Exception {
        long link = id(createLink("MYFATOORAH", 60000));
        var cancelled = post("/api/payment-links/" + link + "/cancel", "", admin).body();
        assertThat(cancelled.path("stillPayable").asBoolean()).isTrue();
        assertThat(pay(booking, 60000, "CASH").status()).isEqualTo(201); // paid at the desk instead

        FakeGateways.only().paid = true; // and then the old link is paid too
        due(link);
        scheduledPass();
        assertThat(account().path("paidMinor").asLong()).isEqualTo(120000);
        assertThat(account().path("balanceMinor").asLong()).isEqualTo(-60000);
    }

    @Test
    void theSchedulerConfirmsPaymentsAndExpiresOldLinks() throws Exception {
        long link = id(createLink("MYFATOORAH", 25000));
        jdbc.sql("UPDATE payment_links SET expires_at = '2000-01-01'").update();
        due(link);
        scheduledPass();
        var expired = account().path("links").get(0);
        assertThat(expired.path("status").asString()).isEqualTo("EXPIRED");
        assertThat(expired.path("stillPayable").asBoolean()).isTrue();

        FakeGateways.only().paid = true;
        due(link);
        scheduledPass();
        assertThat(paid()).isEqualTo(25000);

        // Once the watch period is over, a link is no longer asked about.
        clearMoney();
        long old = id(createLink("MYFATOORAH", 25000));
        post("/api/payment-links/" + old + "/cancel", "", admin);
        jdbc.sql("UPDATE payment_links SET watch_until = '2000-01-01'").update();
        due(old);
        int calls = FakeGateways.CALLS.size();
        scheduledPass();
        assertThat(FakeGateways.CALLS).hasSize(calls);
    }

    @Test
    void anOnlinePaymentIsRefundedWithThePortalReferenceNotReversed() throws Exception {
        long link = id(createLink("STRIPE", 25000));
        FakeGateways.only().paid = true;
        check(link);
        long payment = account().path("payments").get(0).path("id").asLong();
        assertThat(post("/api/payments/" + payment + "/reverse", Map.of("reason", "x"), admin).code())
                .isEqualTo("NOT_REVERSIBLE");
        assertThat(refund(payment, 25000, null).code()).isEqualTo("REFUND_REFERENCE_REQUIRED");
        int calls = FakeGateways.CALLS.size();
        assertThat(refund(payment, 25000, "re_123").status()).isEqualTo(201);
        assertThat(FakeGateways.CALLS).as("GUEST never moves money back itself").hasSize(calls);
        assertThat(paid()).isZero();
    }

    @Test
    void aGatewayMustBeSwitchedOnAndSupportTheCurrency() throws Exception {
        put("/api/payment-gateways/STRIPE", Map.of("enabled", false), admin);
        assertThat(createLink("STRIPE", 100).code()).isEqualTo("GATEWAY_UNAVAILABLE");
        assertThat(createLink("MYFATOORAH", 60001).code()).isEqualTo("AMOUNT_EXCEEDS_BALANCE");

        jdbc.sql("UPDATE hotel_settings SET currency_code = 'KWD'").update();
        var states = get("/api/payment-gateways", admin).body();
        for (var state : states) {
            assertThat(state.path("supported").asBoolean()).isFalse();
            assertThat(state.path("available").asBoolean()).isFalse();
        }
        assertThat(get("/api/payment-gateways", admin).raw()).doesNotContain("fake-token", "sk_test");
    }

    private Reply createLink(String provider, long amount) throws Exception {
        return post("/api/reservations/" + booking + "/payment-links", link(provider, amount), admin);
    }

    private String check(long link) throws Exception {
        return post("/api/payment-links/" + link + "/check", "", admin).body().path("status").asString();
    }

    private long paid() throws Exception {
        return account().path("paidMinor").asLong();
    }

    private void due(long link) {
        jdbc.sql("UPDATE payment_links SET next_check_at = '2000-01-01' WHERE id = ?").param(link).update();
    }

    /** Runs one pass of the real scheduler method. */
    private void scheduledPass() throws Exception {
        Object service = context.getBean("paymentLinkService");
        var method = service.getClass().getDeclaredMethod("checkDueLinks");
        method.setAccessible(true);
        method.invoke(org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service));
    }
}
