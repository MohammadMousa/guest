package com.guest.reservation;

import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.common.ApiException;
import com.guest.common.Errors;
import com.guest.room.RoomRepository;
import com.guest.settings.SettingsRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

/**
 * What a guest sees after signing up: the hotel's rooms for their dates, their own bookings, and
 * nothing else. A guest books a kind of room at its current price; the hotel picks the room number.
 */
@RestController
@RequestMapping("/api/portal")
public class PortalController {
    public record Hotel(String nameEn, String nameAr, String currencyCode, int currencyDecimals, LocalDate today,
                        String guestName, String phone, String email) {}

    /** Rooms of one type, capacity and price that are free for every night asked. */
    public record Offer(long roomTypeId, String nameEn, String nameAr, int capacity, long nightlyRateMinor,
                        long nights, long totalMinor, int roomsLeft, String description) {}

    public record BookRequest(@NotNull Long roomTypeId, @NotNull @Min(1) Integer capacity,
                              @NotNull @Min(0) Long nightlyRateMinor, @NotNull LocalDate checkIn,
                              @NotNull LocalDate checkOut, @NotBlank String currencyCode,
                              @Size(max = 1000) String notes) {}

    public record CancelRequest(@NotNull Integer version) {}

    /** A guest's own booking: no staff names, no internal notes. */
    public record Stay(long id, String reservationNumber, String roomNumber, String roomTypeNameEn,
                       String roomTypeNameAr, LocalDate checkIn, LocalDate checkOut, long nights,
                       long nightlyRateMinor, long totalMinor, long extrasMinor, long chargeMinor, long paidMinor,
                       long balanceMinor, ReservationStatus status, boolean awaitingApproval, String cancelReason,
                       int version) {}

    private final ReservationService service;
    private final ReservationRepository reservations;
    private final AvailabilityController availability;
    private final RoomRepository rooms;
    private final SettingsRepository settings;
    private final JdbcClient jdbc;

    PortalController(ReservationService service, ReservationRepository reservations,
                     AvailabilityController availability, RoomRepository rooms, SettingsRepository settings,
                     JdbcClient jdbc) {
        this.service = service;
        this.reservations = reservations;
        this.availability = availability;
        this.rooms = rooms;
        this.settings = settings;
        this.jdbc = jdbc;
    }

    @Requires(Permission.BOOK_ONLINE)
    @GetMapping("/hotel")
    Hotel hotel(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user) {
        var hotel = settings.get();
        return jdbc.sql("SELECT g.full_name, g.phone, g.email FROM users u JOIN guests g ON g.id = u.guest_id "
                        + "WHERE u.id = ?")
                .param(user.id())
                .query((rs, i) -> new Hotel(hotel.hotelNameEn(), hotel.hotelNameAr(), hotel.currencyCode(),
                        hotel.currencyDecimals(), hotel.today(), rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional()
                .orElseThrow(ApiException::forbidden);
    }

    @Requires(Permission.BOOK_ONLINE)
    @GetMapping("/offers")
    List<Offer> offers(@RequestParam LocalDate checkIn, @RequestParam LocalDate checkOut) {
        requireFuture(checkIn);
        long nights = ChronoUnit.DAYS.between(checkIn, checkOut);
        record Key(long type, int capacity, long price) {}
        var groups = availability.bookable(checkIn, checkOut, null, null).stream()
                .collect(Collectors.groupingBy(r -> new Key(r.roomTypeId(), r.capacity(), r.defaultPriceMinor()),
                        LinkedHashMap::new, Collectors.toList()));
        return groups.values().stream()
                .map(list -> {
                    var room = list.getFirst();
                    return new Offer(room.roomTypeId(), room.roomTypeNameEn(), room.roomTypeNameAr(), room.capacity(),
                            room.defaultPriceMinor(), nights, Math.multiplyExact(nights, room.defaultPriceMinor()),
                            list.size(), list.stream().map(RoomRepository.Room::description)
                            .filter(d -> d != null && !d.isBlank()).findFirst().orElse(null));
                })
                .sorted(Comparator.comparingLong(Offer::nightlyRateMinor).thenComparingInt(Offer::capacity))
                .toList();
    }

    /** Takes the first free room of the kind asked; if another booking just took it, tries the next. */
    @Requires(Permission.BOOK_ONLINE)
    @PostMapping("/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    Stay book(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @Valid @RequestBody BookRequest body) {
        long guestId = guestId(user);
        requireFuture(body.checkIn());
        var candidates = availability.bookable(body.checkIn(), body.checkOut(), body.roomTypeId(), null).stream()
                .filter(r -> r.capacity() == body.capacity() && r.defaultPriceMinor() == body.nightlyRateMinor())
                .toList();
        for (var room : candidates) {
            try {
                return stay(service.createOnline(user.id(), guestId, room.id(), body.checkIn(), body.checkOut(),
                        body.notes(), body.currencyCode()));
            } catch (ApiException e) {
                if (!e.code().equals("ROOM_NOT_AVAILABLE")) throw e;
            }
        }
        throw Errors.conflict("SOLD_OUT", "No room of this kind is free for these dates any more");
    }

    @Requires(Permission.BOOK_ONLINE)
    @GetMapping("/reservations")
    List<Stay> mine(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user) {
        var filter = new ReservationRepository.Filter(null, guestId(user), null, null, null, null);
        var types = types();
        return reservations.search(filter, 100, 0).stream().map(r -> stay(r, types)).toList();
    }

    /** A guest may cancel a booking that has not started; the hotel handles anything already paid. */
    @Requires(Permission.BOOK_ONLINE)
    @PostMapping("/reservations/{id}/cancel")
    Stay cancel(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                @Valid @RequestBody CancelRequest body) {
        var current = reservations.findById(id).orElseThrow(Errors::notFound);
        if (current.guestId() != guestId(user)) throw Errors.notFound();
        return stay(service.cancel(user.id(), id, "Cancelled online by the guest", body.version()));
    }

    private void requireFuture(LocalDate checkIn) {
        if (checkIn.isBefore(settings.get().today())) {
            throw Errors.badRequest("CHECK_IN_IN_PAST", "The check-in date has passed");
        }
    }

    private long guestId(CurrentUser user) {
        return jdbc.sql("SELECT guest_id FROM users WHERE id = ? AND guest_id IS NOT NULL")
                .param(user.id()).query(Long.class).optional().orElseThrow(ApiException::forbidden);
    }

    private java.util.Map<Long, RoomRepository.Room> types() {
        return rooms.find(null, null, true).stream()
                .collect(Collectors.toMap(RoomRepository.Room::id, Function.identity()));
    }

    private Stay stay(Reservation r) {
        return stay(r, types());
    }

    private static Stay stay(Reservation r, java.util.Map<Long, RoomRepository.Room> rooms) {
        var room = rooms.get(r.roomId());
        return new Stay(r.id(), r.reservationNumber(), r.roomNumber(), room == null ? null : room.roomTypeNameEn(),
                room == null ? null : room.roomTypeNameAr(), r.checkIn(), r.checkOut(), r.nights(),
                r.nightlyRateMinor(), r.stayed().finalTotalMinor() == null ? r.totalMinor()
                : r.stayed().finalTotalMinor(), r.money().extrasMinor(), r.money().chargeMinor(),
                r.money().paidMinor(), r.money().balanceMinor(), r.status(), r.awaitingApproval(),
                r.cancelReason(), r.version());
    }
}
