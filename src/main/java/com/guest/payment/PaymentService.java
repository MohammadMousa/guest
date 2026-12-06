package com.guest.payment;

import com.guest.audit.AuditLog;
import com.guest.common.Errors;
import com.guest.common.Text;
import com.guest.reservation.ReservationLedger;
import com.guest.settings.HotelSettings;
import com.guest.settings.SettingsRepository;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every payment, reversal and refund is added here, with the reservation's row locked, so two requests
 * cannot both spend the same balance. READ_COMMITTED lets each check see what was saved while waiting.
 */
@Service
class PaymentService {
    private static final int MAX_BACKDATE_DAYS = 365;

    private final PaymentRepository payments;
    private final PaymentLinkRepository links;
    private final ReservationLedger ledger;
    private final SettingsRepository settings;
    private final AuditLog audit;

    PaymentService(PaymentRepository payments, PaymentLinkRepository links, ReservationLedger ledger,
                   SettingsRepository settings, AuditLog audit) {
        this.payments = payments;
        this.links = links;
        this.ledger = ledger;
        this.settings = settings;
        this.audit = audit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Payment record(long userId, long reservationId, long amountMinor, String currencyCode, PaymentMethod method,
                          LocalDate date, String reference, String notes, String requestKey) {
        HotelSettings hotel = settings.lockShared();
        var account = ledger.lock(reservationId).orElseThrow(Errors::notFound);
        var repeat = repeated(requestKey, reservationId, PaymentType.PAYMENT, amountMinor);
        if (repeat.isPresent()) return repeat.get();
        requireCurrency(hotel, currencyCode);
        // Otherwise the guest could pay the same money twice: here and through the link.
        if (links.hasOpenLink(reservationId)) throw openLink();
        if (amountMinor > account.balanceMinor()) {
            throw Errors.conflict("AMOUNT_EXCEEDS_BALANCE", "The amount is more than the outstanding balance");
        }
        long id = payments.insert(new PaymentRepository.NewPayment(reservationId, PaymentType.PAYMENT, amountMinor,
                method, "MANUAL", paymentDate(date, hotel.today()), Text.optional(reference), Text.optional(notes),
                null, null, requestKey, userId));
        ledger.approveIfPaid(reservationId);
        audit.record(userId, "PAYMENT_RECORDED", "PAYMENT", id,
                "reservation %d, %d %s".formatted(reservationId, amountMinor, method));
        return find(id);
    }

    /** Cancels a mistaken record in full: the money was never received. Online payments were, so they are refunded. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Payment reverse(long userId, long paymentId, String reason) {
        HotelSettings hotel = settings.lockShared();
        Payment original = lockOriginal(paymentId);
        if (!original.reversible()) {
            throw Errors.conflict("NOT_REVERSIBLE",
                    "Only a manual payment without corrections can be reversed. Use a refund");
        }
        long id = payments.insert(new PaymentRepository.NewPayment(original.reservationId(), PaymentType.REVERSAL,
                -original.amountMinor(), original.method(), "MANUAL", hotel.today(), null, Text.trim(reason),
                paymentId, null, null, userId));
        audit.record(userId, "PAYMENT_REVERSED", "PAYMENT", id, "payment " + paymentId);
        return find(id);
    }

    /**
     * Records money that has already been given back. GUEST sends nothing to a gateway: an online
     * payment is refunded in the gateway's own portal first.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Payment refund(long userId, long paymentId, long amountMinor, String currencyCode, PaymentMethod method,
                          LocalDate date, String reference, String reason, String requestKey) {
        HotelSettings hotel = settings.lockShared();
        Payment original = lockOriginal(paymentId);
        var repeat = repeated(requestKey, original.reservationId(), PaymentType.REFUND, -amountMinor);
        if (repeat.isPresent()) return repeat.get();
        requireCurrency(hotel, currencyCode);
        if (amountMinor > original.refundableMinor()) {
            throw Errors.conflict("AMOUNT_EXCEEDS_PAYMENT", "The amount is more than what is left of this payment");
        }
        if (!original.source().equals("MANUAL") && Text.optional(reference) == null) {
            throw Errors.badRequest("REFUND_REFERENCE_REQUIRED",
                    "Enter the refund reference from the gateway's portal");
        }
        long id = payments.insert(new PaymentRepository.NewPayment(original.reservationId(), PaymentType.REFUND,
                -amountMinor, method, "MANUAL", paymentDate(date, hotel.today()), Text.optional(reference),
                Text.trim(reason), paymentId, null, requestKey, userId));
        audit.record(userId, "PAYMENT_REFUNDED", "PAYMENT", id, "payment %d, %d".formatted(paymentId, amountMinor));
        return find(id);
    }

    /** The payment, re-read after its reservation is locked. */
    private Payment lockOriginal(long paymentId) {
        Payment before = find(paymentId);
        ledger.lock(before.reservationId()).orElseThrow(Errors::notFound);
        Payment original = find(paymentId);
        if (original.type() != PaymentType.PAYMENT) {
            throw Errors.conflict("NOT_REVERSIBLE", "A reversal or refund cannot be corrected");
        }
        return original;
    }

    private Optional<Payment> repeated(String requestKey, long reservationId, PaymentType type, long amountMinor) {
        var existing = payments.findByRequestKey(requestKey);
        if (existing.isPresent() && (existing.get().reservationId() != reservationId
                || existing.get().type() != type || existing.get().amountMinor() != amountMinor)) {
            throw Errors.conflict("REQUEST_KEY_REUSED", "This request was already used for a different payment");
        }
        return existing;
    }

    private static LocalDate paymentDate(LocalDate given, LocalDate today) {
        LocalDate date = given == null ? today : given;
        if (date.isAfter(today) || date.isBefore(today.minusDays(MAX_BACKDATE_DAYS))) {
            throw Errors.badRequest("INVALID_PAYMENT_DATE", "The payment date must be within the past year");
        }
        return date;
    }

    static void requireCurrency(HotelSettings hotel, String code) {
        if (!hotel.currencyCode().equals(code)) {
            throw Errors.conflict("CURRENCY_CHANGED", "The hotel's currency has changed. Reload and try again");
        }
    }

    static RuntimeException openLink() {
        return Errors.conflict("PAYMENT_LINK_OPEN", "A payment link is open for this reservation. Cancel it first");
    }

    private Payment find(long id) {
        return payments.findById(id).orElseThrow(Errors::notFound);
    }
}
