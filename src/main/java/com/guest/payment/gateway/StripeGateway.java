package com.guest.payment.gateway;

import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Stripe Checkout Sessions. */
@Component
class StripeGateway implements PaymentGateway {
    /**
     * Two-decimal currencies only. Stripe has its own rules for some others; do not add one here
     * without checking how Stripe wants its amounts.
     */
    private static final Set<String> CURRENCIES = Set.of("SAR", "AED", "QAR", "EGP", "USD", "EUR", "GBP");

    private final PaymentProperties properties;
    private final GatewayHttp http;

    StripeGateway(PaymentProperties properties, GatewayHttp http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public Provider provider() { return Provider.STRIPE; }

    @Override
    public boolean isConfigured() {
        String key = properties.stripe().secretKey();
        return !key.isBlank()
                && (properties.liveMode() || key.startsWith("sk_test_") || key.startsWith("rk_test_"));
    }

    @Override
    public boolean supports(String currency) { return CURRENCIES.contains(currency); }

    @Override
    public Link create(NewLink r) {
        var form = new LinkedHashMap<String, String>();
        form.put("mode", "payment");
        form.put("client_reference_id", r.merchantReference());
        form.put("success_url", r.successUrl());
        form.put("cancel_url", r.cancelUrl());
        form.put("expires_at", Long.toString(r.expiresAt().getEpochSecond()));
        form.put("line_items[0][quantity]", "1");
        form.put("line_items[0][price_data][currency]", r.currency().toLowerCase(Locale.ROOT));
        form.put("line_items[0][price_data][unit_amount]", Long.toString(r.amountMinor()));
        form.put("line_items[0][price_data][product_data][name]", r.description());

        JsonNode reply = http.send("Stripe", request("/v1/checkout/sessions")
                .header("Content-Type", "application/x-www-form-urlencoded")
                // The same key for the same link, so a repeated call cannot create a second session.
                .header("Idempotency-Key", r.merchantReference())
                .POST(HttpRequest.BodyPublishers.ofString(encode(form))));
        String id = reply.path("id").asString("");
        String url = reply.path("url").asString("");
        if (id.isEmpty() || !url.startsWith("http")) throw new GatewayException("Stripe sent no payment link");
        return new Link(id, url);
    }

    @Override
    public Status check(String reference, int decimals) {
        JsonNode s = session(reference);
        // "complete" does not mean paid; only payment_status says the money was taken.
        if ("paid".equals(s.path("payment_status").asString(""))) {
            JsonNode total = s.path("amount_total");
            return new Status(State.PAID, total.isIntegralNumber() ? total.asLong() : null,
                    s.path("currency").asString("").toUpperCase(Locale.ROOT),
                    s.path("client_reference_id").asString(""), null);
        }
        return switch (s.path("status").asString("")) {
            case "expired" -> Status.of(State.CLOSED);
            // complete but unpaid: a method that settles later, so keep watching.
            case "open", "complete" -> Status.of(State.OPEN);
            default -> throw new GatewayException("Stripe sent an unknown session status");
        };
    }

    @Override
    public boolean cancel(String reference) {
        JsonNode reply = http.send("Stripe", request("/v1/checkout/sessions/" + path(reference) + "/expire")
                .POST(HttpRequest.BodyPublishers.noBody()));
        return "expired".equals(reply.path("status").asString(""));
    }

    private JsonNode session(String reference) {
        return http.send("Stripe", request("/v1/checkout/sessions/" + path(reference)).GET());
    }

    private HttpRequest.Builder request(String path) {
        return GatewayHttp.request(properties.stripe().baseUrl(), path, properties.stripe().secretKey());
    }

    private static String path(String reference) {
        return URLEncoder.encode(reference, StandardCharsets.UTF_8);
    }

    private static String encode(Map<String, String> form) {
        return form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }
}
