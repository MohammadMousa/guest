package com.guest.payment.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** From the environment. Secrets: never log them or send them to a client. */
@ConfigurationProperties("guest.payments")
public record PaymentProperties(boolean liveMode, boolean reconcilerEnabled, String returnBaseUrl, Stripe stripe,
                                MyFatoorah myfatoorah) {
    public record Stripe(String secretKey, String baseUrl) {}

    public record MyFatoorah(String apiKey, String baseUrl, int paymentMethodId, String accountCurrency) {}
}
