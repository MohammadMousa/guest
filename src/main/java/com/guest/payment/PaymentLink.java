package com.guest.payment;

import com.guest.payment.gateway.Provider;
import java.time.Instant;

/**
 * @param url          shown as a link and as a QR code
 * @param stillPayable cancelled or expired here, but the gateway may still accept money for it
 */
public record PaymentLink(long id, long reservationId, Provider provider, long amountMinor, String currencyCode,
                          LinkStatus status, String url, String detail, boolean stillPayable, Instant createdAt,
                          Instant expiresAt) {

    /** What the server needs but never sends out. */
    record Internal(PaymentLink link, String merchantReference, String gatewayReference, long createdBy,
                    Instant watchUntil) {}
}
