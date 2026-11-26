package com.guest.payment.gateway;

import java.time.Instant;

/**
 * One online payment provider. Amounts are in the currency's smallest unit. A guest pays on the
 * provider's own page, opened in a browser or by scanning its address as a QR code.
 */
public interface PaymentGateway {

    record NewLink(String merchantReference, long amountMinor, String currency, int decimals, String description,
                   String successUrl, String cancelUrl, Instant expiresAt) {}

    record Link(String gatewayReference, String url) {}

    enum State {
        /** The money has been taken. */
        PAID,
        /** Not paid yet, and the link may still be paid. */
        OPEN,
        /** The gateway says this link can no longer be paid. */
        CLOSED
    }

    /** {@code amountMinor}, {@code currency} and {@code merchantReference} are what the gateway reports for a PAID link. */
    record Status(State state, Long amountMinor, String currency, String merchantReference, String note) {
        static Status of(State state) {
            return new Status(state, null, null, null, null);
        }
    }

    Provider provider();

    /** Keys are present and allowed by the live-mode setting. */
    boolean isConfigured();

    boolean supports(String currency);

    Link create(NewLink request);

    /** @throws GatewayException if the answer is unknown; the caller must then assume nothing. */
    Status check(String gatewayReference, int decimals);

    /** True only if the gateway confirms that the link can no longer be paid. */
    boolean cancel(String gatewayReference);
}
