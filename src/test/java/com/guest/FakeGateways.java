package com.guest;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for Stripe and MyFatoorah on this machine, in the shapes their documentation describes.
 * It does not prove the real services behave the same; that needs their test accounts.
 */
final class FakeGateways {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpServer SERVER;

    /** One link as the fake gateway sees it. Tests change it to play the guest. */
    static final class Remote {
        String reference;
        String merchantReference;
        String amount;
        String currency;
        String status = "open";
        boolean paid;
    }

    record Call(String method, String path, String authorization, String idempotencyKey, String body) {}

    static final Map<String, Remote> LINKS = new ConcurrentHashMap<>();
    static final List<Call> CALLS = new CopyOnWriteArrayList<>();
    static volatile boolean down;
    static volatile boolean refuseExpire;
    static volatile long delayMillis;
    private static int next;

    static {
        try {
            SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        SERVER.setExecutor(Executors.newCachedThreadPool());
        SERVER.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = exchange.getRequestURI().getPath();
            CALLS.add(new Call(exchange.getRequestMethod(), path,
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"), body));
            sleep();
            Object reply = down ? null : answer(exchange.getRequestMethod(), path, body);
            byte[] bytes = JSON.writeValueAsString(reply == null ? Map.of("error", "x") : reply)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply == null ? 500 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        SERVER.start();
    }

    private FakeGateways() {}

    static String url() {
        return "http://127.0.0.1:" + SERVER.getAddress().getPort();
    }

    static void reset() {
        LINKS.clear();
        CALLS.clear();
        down = false;
        refuseExpire = false;
        delayMillis = 0;
    }

    static Remote only() {
        if (LINKS.size() != 1) throw new AssertionError("expected one link, found " + LINKS.size());
        return LINKS.values().iterator().next();
    }

    private static void sleep() {
        try {
            if (delayMillis > 0) Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static synchronized Remote create(String merchantReference, String amount, String currency) {
        var remote = new Remote();
        remote.reference = "ref_" + (++next);
        remote.merchantReference = merchantReference;
        remote.amount = amount;
        remote.currency = currency;
        LINKS.put(remote.reference, remote);
        return remote;
    }

    private static Object answer(String method, String path, String body) {
        if (path.equals("/v1/checkout/sessions") && method.equals("POST")) {
            var form = form(body);
            var r = create(form.get("client_reference_id"), form.get("line_items[0][price_data][unit_amount]"),
                    form.get("line_items[0][price_data][currency]"));
            return Map.of("id", r.reference, "url", "https://checkout.example/" + r.reference);
        }
        if (path.startsWith("/v1/checkout/sessions/")) {
            String[] parts = path.substring("/v1/checkout/sessions/".length()).split("/");
            Remote r = LINKS.get(parts[0]);
            if (r == null) return null;
            if (parts.length == 2) {
                if (refuseExpire || r.paid) return null;
                r.status = "expired";
            }
            return Map.of("id", r.reference, "status", r.status, "payment_status", r.paid ? "paid" : "unpaid",
                    "amount_total", Long.parseLong(r.amount), "currency", r.currency,
                    "client_reference_id", r.merchantReference);
        }
        if (path.equals("/v2/ExecutePayment")) {
            var json = JSON.readTree(body);
            var r = create(json.path("CustomerReference").asString(), json.path("InvoiceValue").asString(),
                    json.path("DisplayCurrencyIso").asString());
            return Map.of("IsSuccess", true, "Data",
                    Map.of("InvoiceId", r.reference, "PaymentURL", "https://pay.example/" + r.reference));
        }
        if (path.equals("/v2/GetPaymentStatus")) {
            Remote r = LINKS.get(JSON.readTree(body).path("Key").asString());
            if (r == null) return null;
            String status = r.paid ? "Paid" : r.status.equals("expired") ? "Canceled" : "Pending";
            return Map.of("IsSuccess", true, "Data", Map.of("InvoiceStatus", status,
                    "InvoiceValue", new java.math.BigDecimal(r.amount), "CustomerReference", r.merchantReference));
        }
        return null;
    }

    private static Map<String, String> form(String body) {
        var values = new HashMap<String, String>();
        for (String pair : new ArrayList<>(List.of(body.split("&")))) {
            int eq = pair.indexOf('=');
            values.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return values;
    }
}
