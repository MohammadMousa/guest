package com.guest.payment;

import com.guest.audit.AuditLog;
import com.guest.common.ApiException;
import com.guest.common.Errors;
import com.guest.payment.gateway.GatewayException;
import com.guest.payment.gateway.PaymentGateway;
import com.guest.payment.gateway.PaymentProperties;
import com.guest.payment.gateway.Provider;
import com.guest.reservation.ReservationLedger;
import com.guest.settings.HotelSettings;
import com.guest.settings.SettingsRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Online payment links. A gateway is never called while a database transaction is open. Money is
 * recorded only when the gateway itself says a link was paid, with the same amount, currency and
 * reference; a browser returning to the return page proves nothing.
 */
@Service
class PaymentLinkService {
    private static final Logger log = LoggerFactory.getLogger(PaymentLinkService.class);
    /** Stripe requires at least 30 minutes. */
    static final Duration LINK_LIFETIME = Duration.ofMinutes(31);
    /** How long a link that cannot be switched off at the gateway is still watched. */
    static final Duration WATCH_PERIOD = Duration.ofDays(7);

    private final PaymentLinkRepository links;
    private final PaymentRepository payments;
    private final GatewayRegistry gateways;
    private final ReservationLedger ledger;
    private final SettingsRepository settings;
    private final PaymentProperties properties;
    private final AuditLog audit;
    private final Clock clock;
    private final TransactionTemplate transaction;

    PaymentLinkService(PaymentLinkRepository links, PaymentRepository payments, GatewayRegistry gateways,
                       ReservationLedger ledger, SettingsRepository settings, PaymentProperties properties,
                       AuditLog audit, Clock clock, PlatformTransactionManager transactions) {
        this.links = links;
        this.payments = payments;
        this.gateways = gateways;
        this.ledger = ledger;
        this.settings = settings;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    PaymentLink create(long userId, long reservationId, Provider provider, long amountMinor, String currencyCode) {
        Instant now = clock.instant();
        String merchantReference = "GUEST-" + UUID.randomUUID();
        record Prepared(long id, String reservationNumber, int decimals) {}

        // 1. Reserve the one open slot before talking to the gateway.
        Prepared prepared = Objects.requireNonNull(transaction.execute(tx -> {
            HotelSettings hotel = settings.lockShared();
            var account = ledger.lock(reservationId).orElseThrow(Errors::notFound);
            PaymentService.requireCurrency(hotel, currencyCode);
            if (!gateways.state(provider, hotel.currencyCode()).available()) {
                throw Errors.conflict("GATEWAY_UNAVAILABLE", "This payment gateway is not available");
            }
            if (links.hasOpenLink(reservationId)) throw PaymentService.openLink();
            if (amountMinor > account.balanceMinor()) {
                throw Errors.conflict("AMOUNT_EXCEEDS_BALANCE", "The amount is more than the outstanding balance");
            }
            long id = links.insert(reservationId, provider, amountMinor, currencyCode, merchantReference, userId, now,
                    now.plus(LINK_LIFETIME));
            return new Prepared(id, account.reservationNumber(), hotel.currencyDecimals());
        }));

        // 2. Ask the gateway for a page.
        PaymentGateway.Link created;
        try {
            String base = properties.returnBaseUrl().replaceAll("/+$", "");
            created = gateways.get(provider).create(new PaymentGateway.NewLink(merchantReference, amountMinor,
                    currencyCode, prepared.decimals(), "Hotel reservation " + prepared.reservationNumber(),
                    base + "/pay/return", base + "/pay/cancelled", now.plus(LINK_LIFETIME)));
        } catch (GatewayException e) {
            log.warn("Could not create a payment link: {}", e.getMessage());
            links.setStatus(prepared.id(), LinkStatus.FAILED, e.getMessage(), null);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "GATEWAY_ERROR", "The payment gateway did not accept this");
        }

        // 3. Publish it.
        transaction.executeWithoutResult(tx -> {
            links.opened(prepared.id(), created.gatewayReference(), created.url(), now.plusSeconds(5));
            audit.record(userId, "PAYMENT_LINK_CREATED", "PAYMENT_LINK", prepared.id(),
                    "reservation %d, %d via %s".formatted(reservationId, amountMinor, provider));
        });
        return get(prepared.id());
    }

    PaymentLink get(long id) {
        return find(id).link();
    }

    /**
     * Stops a link blocking the reservation. If the gateway cannot switch it off, it is still watched,
     * and any money that arrives is recorded.
     */
    PaymentLink cancel(long userId, long id) {
        var current = find(id);
        if (current.link().status() != LinkStatus.PENDING) return current.link();
        // It may have just been paid.
        refresh(id);
        current = find(id);
        if (current.link().status() != LinkStatus.PENDING) return current.link();

        boolean closed = false;
        try {
            closed = gateways.get(current.link().provider()).cancel(current.gatewayReference());
        } catch (GatewayException e) {
            log.warn("Could not cancel payment link {}: {}", id, e.getMessage());
        }
        boolean off = closed;
        transaction.executeWithoutResult(tx -> {
            ledger.lock(find(id).link().reservationId());
            var locked = links.lock(id).orElseThrow(Errors::notFound);
            if (locked.link().status() != LinkStatus.PENDING) return;
            links.setStatus(id, LinkStatus.CANCELLED, null,
                    off ? null : locked.link().createdAt().plus(WATCH_PERIOD));
            links.scheduleNextCheck(id, clock.instant().plusSeconds(30));
            audit.record(userId, "PAYMENT_LINK_CANCELLED", "PAYMENT_LINK", id,
                    off ? "closed at gateway" : "may still be payable");
        });
        return get(id);
    }

    /** Asks the gateway about one link now and applies the answer. An unknown answer changes nothing. */
    PaymentLink refresh(long id) {
        var found = find(id);
        if (found.gatewayReference() == null || !isWatched(found)) return found.link();
        int decimals = Currency.getInstance(found.link().currencyCode()).getDefaultFractionDigits();
        PaymentGateway.Status status;
        try {
            status = gateways.get(found.link().provider()).check(found.gatewayReference(), decimals);
        } catch (GatewayException e) {
            log.debug("Payment link {} not checked: {}", id, e.getMessage());
            return found.link();
        }
        apply(id, status);
        return get(id);
    }

    /** One pass over the links that are due. Called by the scheduler. */
    int checkDueLinks() {
        Instant now = clock.instant();
        links.failAbandoned(now.minus(Duration.ofMinutes(2)));
        var due = links.due(now, 10);
        for (long id : due) {
            var link = find(id).link();
            Duration age = Duration.between(link.createdAt(), now);
            Duration wait = link.status() != LinkStatus.PENDING ? Duration.ofMinutes(10)
                    : age.toMinutes() < 2 ? Duration.ofSeconds(5) : Duration.ofSeconds(15);
            links.scheduleNextCheck(id, now.plus(wait));
            try {
                refresh(id);
            } catch (RuntimeException e) {
                // One bad link must not stop the others.
                log.warn("Checking payment link {} failed", id, e);
            }
        }
        return due.size();
    }

    private void apply(long id, PaymentGateway.Status status) {
        transaction.executeWithoutResult(tx -> {
            HotelSettings hotel = settings.lockShared();
            long reservationId = find(id).link().reservationId();
            ledger.lock(reservationId);
            var locked = links.lock(id).orElseThrow(Errors::notFound);
            if (!isWatched(locked)) return;
            PaymentLink link = locked.link();
            Instant now = clock.instant();

            switch (status.state()) {
                case PAID -> {
                    boolean matches = status.amountMinor() != null && status.amountMinor() == link.amountMinor()
                            && link.currencyCode().equals(status.currency())
                            && locked.merchantReference().equals(status.merchantReference());
                    if (!matches) {
                        log.error("Payment link {} is reported paid but does not match; it needs review", id);
                        links.setStatus(id, LinkStatus.NEEDS_REVIEW,
                                "Gateway reports %s %s. Check it in the gateway portal".formatted(
                                        status.amountMinor(), status.currency()), null);
                        return;
                    }
                    // Money received is always recorded, even if the link was cancelled or the balance has changed.
                    long paymentId = payments.insert(new PaymentRepository.NewPayment(reservationId,
                            PaymentType.PAYMENT, link.amountMinor(), PaymentMethod.CARD, link.provider().name(),
                            hotel.today(), locked.gatewayReference(), null, null, locked.gatewayReference(), null,
                            locked.createdBy()));
                    links.setStatus(id, LinkStatus.PAID, null, null);
                    ledger.approveIfPaid(reservationId);
                    audit.record(locked.createdBy(), "ONLINE_PAYMENT_CONFIRMED", "PAYMENT", paymentId,
                            "reservation %d, link %d".formatted(reservationId, id));
                }
                case CLOSED -> links.setStatus(id,
                        link.status() == LinkStatus.CANCELLED ? LinkStatus.CANCELLED : LinkStatus.EXPIRED, null, null);
                case OPEN -> {
                    if (link.status() == LinkStatus.PENDING && now.isAfter(link.expiresAt())) {
                        links.setStatus(id, LinkStatus.EXPIRED, null, link.createdAt().plus(WATCH_PERIOD));
                    }
                }
            }
        });
    }

    private boolean isWatched(PaymentLink.Internal link) {
        LinkStatus status = link.link().status();
        return status == LinkStatus.PENDING
                || ((status == LinkStatus.CANCELLED || status == LinkStatus.EXPIRED)
                && link.watchUntil() != null && link.watchUntil().isAfter(clock.instant()));
    }

    private PaymentLink.Internal find(long id) {
        return links.findById(id).orElseThrow(Errors::notFound);
    }
}
