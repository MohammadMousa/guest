package com.guest.reservation;

import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.common.Errors;
import com.guest.common.Text;
import com.guest.settings.SettingsRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * Reservations show guest details and money, so reading them needs VIEW_GUESTS. Viewers use the
 * availability overview instead. Reservations are cancelled, never deleted.
 */
@RestController
public class ReservationController {
    private static final long MAX_RATE_MINOR = 1_000_000_000_000L;

    /** The total is always calculated here. {@code version} is required when editing. */
    public record StayRequest(@NotNull Long guestId, @NotNull Long roomId, @NotNull LocalDate checkIn,
                              @NotNull LocalDate checkOut, @NotNull @Min(0) @Max(MAX_RATE_MINOR) Long nightlyRateMinor,
                              @NotBlank String currencyCode, @Size(max = 1000) String notes, Integer version) {
        ReservationRepository.Stay stay() {
            return new ReservationRepository.Stay(guestId, roomId, checkIn, checkOut, nightlyRateMinor,
                    Text.optional(notes));
        }
    }

    public record CancelRequest(@Size(max = 500) String reason, @NotNull Integer version) {}

    public record VersionRequest(@NotNull Integer version) {}

    public record ExtendRequest(@NotNull LocalDate checkOut, @NotNull Integer version) {}

    public record CheckOutRequest(@NotNull Long expectedTotalMinor, @NotNull Long expectedBalanceMinor,
                                  @NotNull Integer version) {}

    public record ReservationPage(List<Reservation> items, long total, int page, int size) {}

    private final ReservationService service;
    private final ReservationRepository reservations;
    private final SettingsRepository settings;

    ReservationController(ReservationService service, ReservationRepository reservations, SettingsRepository settings) {
        this.service = service;
        this.reservations = reservations;
        this.settings = settings;
    }

    @Requires(Permission.VIEW_GUESTS)
    @GetMapping("/api/reservations")
    ReservationPage search(@RequestParam(required = false) ReservationStatus status,
                           @RequestParam(required = false) Long guestId,
                           @RequestParam(required = false) Long roomId,
                           @RequestParam(name = "q", required = false) String query,
                           @RequestParam(required = false) LocalDate from,
                           @RequestParam(required = false) LocalDate to,
                           @RequestParam(defaultValue = "false") boolean awaitingApproval,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "20") int size) {
        int pageSize = Math.clamp(size, 1, 100);
        int pageNumber = Math.clamp(page, 0, 100_000);
        var filter = new ReservationRepository.Filter(status, guestId, roomId, query, from, to, awaitingApproval);
        return new ReservationPage(reservations.search(filter, pageSize, (long) pageNumber * pageSize),
                reservations.count(filter), pageNumber, pageSize);
    }

    @Requires(Permission.VIEW_GUESTS)
    @GetMapping("/api/reservations/{id}")
    Reservation get(@PathVariable long id) {
        return reservations.findById(id).orElseThrow(Errors::notFound);
    }

    /** What to warn about before putting a room into maintenance or deactivating it. */
    @Requires(Permission.MANAGE_ROOMS)
    @GetMapping("/api/rooms/{id}/reservations")
    List<Reservation> openForRoom(@PathVariable long id) {
        return reservations.openForRoom(id, settings.get().today());
    }

    @Requires(Permission.MANAGE_RESERVATIONS)
    @PostMapping("/api/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    Reservation create(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
                       @Valid @RequestBody StayRequest body) {
        return service.create(user.id(), body.stay(), body.currencyCode());
    }

    @Requires(Permission.MANAGE_RESERVATIONS)
    @PutMapping("/api/reservations/{id}")
    Reservation update(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                       @Valid @RequestBody StayRequest body) {
        if (body.version() == null) throw Errors.stale();
        return service.update(user.id(), id, body.stay(), body.currencyCode(), body.version());
    }

    @Requires(Permission.MANAGE_RESERVATIONS)
    @PostMapping("/api/reservations/{id}/cancel")
    Reservation cancel(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                       @Valid @RequestBody CancelRequest body) {
        return service.cancel(user.id(), id, body.reason(), body.version());
    }

    /** Confirms a guest's online booking. Rejecting one is cancelling it, with a reason. */
    @Requires(Permission.MANAGE_RESERVATIONS)
    @PostMapping("/api/reservations/{id}/approve")
    Reservation approve(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                        @Valid @RequestBody VersionRequest body) {
        return service.approve(user.id(), id, body.version());
    }

    @Requires(Permission.CHECK_IN_OUT)
    @PostMapping("/api/reservations/{id}/check-in")
    Reservation checkIn(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                        @Valid @RequestBody VersionRequest body) {
        return service.checkIn(user.id(), id, body.version());
    }

    @Requires(Permission.MANAGE_RESERVATIONS)
    @PostMapping("/api/reservations/{id}/extend")
    Reservation extend(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                       @Valid @RequestBody ExtendRequest body) {
        return service.extend(user.id(), id, body.checkOut(), body.version());
    }

    @Requires(Permission.CHECK_IN_OUT)
    @GetMapping("/api/reservations/{id}/check-out")
    CheckOutQuote checkOutQuote(@PathVariable long id) {
        return service.quote(id);
    }

    @Requires(Permission.CHECK_IN_OUT)
    @PostMapping("/api/reservations/{id}/check-out")
    Reservation checkOut(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                         @Valid @RequestBody CheckOutRequest body) {
        return service.checkOut(user.id(), id, body.expectedTotalMinor(), body.expectedBalanceMinor(),
                body.version());
    }
}
