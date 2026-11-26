package com.guest.payment.gateway;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * MyFatoorah v2 ExecutePayment and GetPaymentStatus, the calls waha uses.
 *
 * <p>MyFatoorah's documentation says InvoiceValue is in the account's base currency. So this gateway
 * is only offered when the hotel's currency is that currency, which makes the paid amount comparable.
 */
@Component
class MyFatoorahGateway implements PaymentGateway {
    private final PaymentProperties properties;
    private final GatewayHttp http;

    MyFatoorahGateway(PaymentProperties properties, GatewayHttp http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public Provider provider() { return Provider.MYFATOORAH; }

    @Override
    public boolean isConfigured() {
        var config = properties.myfatoorah();
        if (config.apiKey().isBlank() || config.accountCurrency().isBlank()) return false;
        String host;
        try {
            host = URI.create(config.baseUrl()).getHost();
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (host == null) return false;
        boolean local = host.equals("localhost") || host.equals("127.0.0.1");
        if (!local && !config.baseUrl().startsWith("https://")) return false;
        return properties.liveMode() || local || host.equals("apitest.myfatoorah.com");
    }

    @Override
    public boolean supports(String currency) {
        return currency.equalsIgnoreCase(properties.myfatoorah().accountCurrency().strip());
    }

    @Override
    public Link create(NewLink r) {
        var body = new LinkedHashMap<String, Object>();
        body.put("PaymentMethodId", properties.myfatoorah().paymentMethodId());
        // Required by MyFatoorah. The guest's name is deliberately not sent.
        body.put("CustomerName", "Hotel guest");
        body.put("CustomerReference", r.merchantReference());
        body.put("InvoiceValue", BigDecimal.valueOf(r.amountMinor(), r.decimals()));
        body.put("DisplayCurrencyIso", r.currency());
        body.put("CallBackUrl", r.successUrl());
        body.put("ErrorUrl", r.cancelUrl());

        JsonNode data = call("/v2/ExecutePayment", body);
        String id = data.path("InvoiceId").asString("");
        String url = data.path("PaymentURL").asString("");
        if (id.isEmpty() || !url.startsWith("http")) throw new GatewayException("MyFatoorah sent no payment link");
        return new Link(id, url);
    }

    @Override
    public Status check(String reference, int decimals) {
        JsonNode data = call("/v2/GetPaymentStatus", Map.of("Key", reference, "KeyType", "InvoiceId"));
        String status = data.path("InvoiceStatus").asString("");
        if ("Paid".equalsIgnoreCase(status)) {
            return new Status(State.PAID, minor(data.path("InvoiceValue"), decimals),
                    // The invoice value is in the account currency by definition; see the class comment.
                    properties.myfatoorah().accountCurrency().strip().toUpperCase(java.util.Locale.ROOT),
                    data.path("CustomerReference").asString(""), null);
        }
        if ("Canceled".equalsIgnoreCase(status)) return Status.of(State.CLOSED);
        // A declined card leaves the invoice Pending: the guest may try again with the same link.
        if ("Pending".equalsIgnoreCase(status)) return Status.of(State.OPEN);
        throw new GatewayException("MyFatoorah sent an unknown invoice status");
    }

    /** Not offered: the link may still be payable, so GUEST keeps watching it. */
    @Override
    public boolean cancel(String reference) { return false; }

    private JsonNode call(String path, Object body) {
        JsonNode reply = http.send("MyFatoorah", GatewayHttp
                .request(properties.myfatoorah().baseUrl(), path, properties.myfatoorah().apiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(http.json.writeValueAsString(body))));
        if (!reply.path("IsSuccess").asBoolean(false)) throw new GatewayException("MyFatoorah refused the request");
        return reply.path("Data");
    }

    /** Null if the value is missing or has more decimals than the currency, so it can never match by rounding. */
    private static Long minor(JsonNode value, int decimals) {
        if (!value.isNumber()) return null;
        try {
            return value.decimalValue().movePointRight(decimals).longValueExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }
}
