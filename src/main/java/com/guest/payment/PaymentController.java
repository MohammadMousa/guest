package com.guest.payment;

import com.guest.audit.AuditLog;
import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.common.Errors;
import com.guest.payment.gateway.Provider;
import com.guest.reservation.ReservationLedger;
import com.guest.settings.SettingsRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
public class PaymentController {
    private static final long MAX_AMOUNT = 1_000_000_000_000_000L;

    public record PaymentRequest(@NotNull @Min(1) @Max(MAX_AMOUNT) Long amountMinor, @NotBlank String currencyCode,
                                 @NotNull PaymentMethod method, LocalDate paymentDate,
                                 @Size(max = 100) String reference, @Size(max = 500) String notes,
                                 @NotBlank @Size(min = 16, max = 64) String requestKey) {}

    public record ReversalRequest(@NotBlank @Size(max = 500) String reason) {}

    public record RefundRequest(@NotNull @Min(1) @Max(MAX_AMOUNT) Long amountMinor, @NotBlank String currencyCode,
                                @NotNull PaymentMethod method, LocalDate paymentDate,
                                @Size(max = 100) String reference, @NotBlank @Size(max = 500) String reason,
                                @NotBlank @Size(min = 16, max = 64) String requestKey) {}

    public record LinkRequest(@NotNull Provider provider, @NotNull @Min(1) @Max(MAX_AMOUNT) Long amountMinor,
                              @NotBlank String currencyCode) {}

    public record GatewaySwitch(@NotNull Boolean enabled) {}

    /** A reservation's account. A negative balance means money is owed back to the guest. */
    public record Account(long reservationId, long chargeMinor, long paidMinor, long balanceMinor,
                          List<Payment> payments, List<PaymentLink> links) {}

    public record PaymentPage(List<Payment> items, long total, int page, int size, long receivedMinor,
                              long refundedMinor, long reversedMinor) {}

    private final PaymentService service;
    private final PaymentLinkService linkService;
    private final PaymentRepository payments;
    private final PaymentLinkRepository links;
    private final ReservationLedger ledger;
    private final GatewayRegistry gateways;
    private final SettingsRepository settings;
    private final AuditLog audit;

    PaymentController(PaymentService service, PaymentLinkService linkService, PaymentRepository payments,
                      PaymentLinkRepository links, ReservationLedger ledger, GatewayRegistry gateways,
                      SettingsRepository settings, AuditLog audit) {
        this.service = service;
        this.linkService = linkService;
        this.payments = payments;
        this.links = links;
        this.ledger = ledger;
        this.gateways = gateways;
        this.settings = settings;
        this.audit = audit;
    }

    @Requires(Permission.VIEW_PAYMENTS)
    @GetMapping("/api/reservations/{id}/payments")
    Account account(@PathVariable long id) {
        var account = ledger.find(id).orElseThrow(Errors::notFound);
        return new Account(id, account.chargeMinor(), account.paidMinor(), account.balanceMinor(),
                payments.forReservation(id), links.forReservation(id));
    }

    @Requires(Permission.VIEW_PAYMENTS)
    @GetMapping("/api/payments")
    PaymentPage search(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                       @RequestParam(required = false) PaymentMethod method,
                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        int pageSize = Math.clamp(size, 1, 100);
        int pageNumber = Math.clamp(page, 0, 100_000);
        var filter = new PaymentRepository.Filter(null, from, to, method);
        var totals = payments.totals(filter);
        return new PaymentPage(payments.search(filter, pageSize, (long) pageNumber * pageSize), totals.count(),
                pageNumber, pageSize, totals.receivedMinor(), totals.returnedMinor(), totals.reversedMinor());
    }

    @Requires(Permission.RECORD_PAYMENTS)
    @PostMapping("/api/reservations/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    Payment record(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                   @Valid @RequestBody PaymentRequest b) {
        return service.record(user.id(), id, b.amountMinor(), b.currencyCode(), b.method(), b.paymentDate(),
                b.reference(), b.notes(), b.requestKey());
    }

    @Requires(Permission.REVERSE_PAYMENTS)
    @PostMapping("/api/payments/{id}/reverse")
    @ResponseStatus(HttpStatus.CREATED)
    Payment reverse(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                    @Valid @RequestBody ReversalRequest body) {
        return service.reverse(user.id(), id, body.reason());
    }

    @Requires(Permission.REVERSE_PAYMENTS)
    @PostMapping("/api/payments/{id}/refund")
    @ResponseStatus(HttpStatus.CREATED)
    Payment refund(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                   @Valid @RequestBody RefundRequest b) {
        return service.refund(user.id(), id, b.amountMinor(), b.currencyCode(), b.method(), b.paymentDate(),
                b.reference(), b.reason(), b.requestKey());
    }

    @Requires(Permission.RECORD_PAYMENTS)
    @PostMapping("/api/reservations/{id}/payment-links")
    @ResponseStatus(HttpStatus.CREATED)
    PaymentLink createLink(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                           @Valid @RequestBody LinkRequest body) {
        return linkService.create(user.id(), id, body.provider(), body.amountMinor(), body.currencyCode());
    }

    /** What GUEST currently knows; the scheduler keeps it up to date. */
    @Requires(Permission.VIEW_PAYMENTS)
    @GetMapping("/api/payment-links/{id}")
    PaymentLink link(@PathVariable long id) {
        return linkService.get(id);
    }

    @Requires(Permission.RECORD_PAYMENTS)
    @PostMapping("/api/payment-links/{id}/check")
    PaymentLink check(@PathVariable long id) {
        return linkService.refresh(id);
    }

    @Requires(Permission.RECORD_PAYMENTS)
    @PostMapping("/api/payment-links/{id}/cancel")
    PaymentLink cancel(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id) {
        return linkService.cancel(user.id(), id);
    }

    @Requires(Permission.VIEW_PAYMENTS)
    @GetMapping("/api/payment-gateways")
    List<GatewayRegistry.GatewayState> gateways() {
        return gateways.states(settings.get().currencyCode());
    }

    @Requires(Permission.MANAGE_SETTINGS)
    @PutMapping("/api/payment-gateways/{provider}")
    List<GatewayRegistry.GatewayState> switchGateway(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
                                                     @PathVariable Provider provider,
                                                     @Valid @RequestBody GatewaySwitch body) {
        gateways.setEnabled(provider, body.enabled());
        audit.record(user.id(), "GATEWAY_SWITCHED", "SETTINGS", 1L, provider + " enabled=" + body.enabled());
        return gateways();
    }
}
