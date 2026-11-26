package com.guest.payment;

import java.time.LocalDate;

/**
 * @param amountMinor     negative for a reversal or refund
 * @param refundableMinor what is left of a payment after its corrections; 0 for corrections
 * @param reversible      a manual payment with no corrections yet
 */
public record Payment(long id, long reservationId, String reservationNumber, String guestName, PaymentType type,
                      long amountMinor, PaymentMethod method, String source, LocalDate paymentDate, String reference,
                      String notes, Long correctsId, String recordedBy, long refundableMinor, boolean reversible) {}
