package com.guest.reservation;

import com.guest.audit.AuditLog;
import com.guest.common.Errors;
import com.guest.common.Text;
import com.guest.room.RoomRepository;
import com.guest.room.RoomStatus;
import com.guest.settings.HotelSettings;
import com.guest.settings.SettingsRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every change to a reservation goes through here. MySQL cannot forbid overlapping date ranges itself,
 * so double booking is prevented like this: lock the room's row, then check for an overlap, then save,
 * all in one transaction. A second request for the same room waits at the lock and then sees the first
 * booking. READ_COMMITTED matters: under MySQL's default, the check could read data from before the wait.
 *
 * <p>Locks are always taken in this order: settings (shared), reservation, room.
 */
@Service
class ReservationService {
    static final int MAX_NIGHTS = 365;
    static final int MAX_YEARS_AHEAD = 2;

    private final ReservationRepository reservations;
    private final RoomRepository rooms;
    private final SettingsRepository settings;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Clock clock;

    ReservationService(ReservationRepository reservations, RoomRepository rooms, SettingsRepository settings,
                       JdbcClient jdbc, AuditLog audit, Clock clock) {
        this.reservations = reservations;
        this.rooms = rooms;
        this.settings = settings;
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation create(long userId, ReservationRepository.Stay stay, String currencyCode) {
        HotelSettings hotel = settings.lockShared();
        requireCurrency(hotel, currencyCode);
        requireValidDates(stay.checkIn(), stay.checkOut(), hotel.today());
        if (stay.checkIn().isBefore(hotel.today())) {
            throw Errors.badRequest("CHECK_IN_IN_PAST", "The check-in date has passed");
        }
        requireGuest(stay.guestId());
        requireFreeRoom(stay, hotel.today(), null);
        long id = reservations.insert(stay, userId);
        audit.record(userId, "RESERVATION_CREATED", "RESERVATION", id, describe(stay));
        return find(id);
    }

    /**
     * A guest booking for themself online: always at the room's current price, and waiting for the
     * hotel's approval. It holds the room meanwhile, under the same rules as any booking.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation createOnline(long userId, long guestId, long roomId, LocalDate checkIn, LocalDate checkOut,
                                    String notes, String currencyCode) {
        var room = rooms.findById(roomId)
                .orElseThrow(() -> Errors.badRequest("ROOM_UNAVAILABLE", "This room does not exist"));
        var stay = new ReservationRepository.Stay(guestId, roomId, checkIn, checkOut, room.defaultPriceMinor(),
                Text.optional(notes));
        // create() runs inside this transaction and locks the room before checking it is free.
        long id = create(userId, stay, currencyCode).id();
        reservations.markOnline(id);
        audit.record(userId, "ONLINE_BOOKING", "RESERVATION", id);
        return find(id);
    }

    /** Confirms an online booking. A booking paid in full is approved on its own. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation approve(long userId, long id, int version) {
        Reservation current = lockEditable(id, version);
        if (!current.awaitingApproval()) throw invalidStatus();
        reservations.approve(id, userId, clock.instant());
        audit.record(userId, "BOOKING_APPROVED", "RESERVATION", id);
        return find(id);
    }

    /** Only a reservation that has not started can be edited; during a stay it can only be extended. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation update(long userId, long id, ReservationRepository.Stay stay, String currencyCode, int version) {
        HotelSettings hotel = settings.lockShared();
        requireCurrency(hotel, currencyCode);
        Reservation current = lockEditable(id, version);

        boolean datesChange = !current.checkIn().equals(stay.checkIn()) || !current.checkOut().equals(stay.checkOut());
        boolean roomChanges = current.roomId() != stay.roomId();
        if (datesChange) {
            requireValidDates(stay.checkIn(), stay.checkOut(), hotel.today());
            // A late arrival keeps its original date, but a date cannot be moved into the past.
            if (!current.checkIn().equals(stay.checkIn()) && stay.checkIn().isBefore(hotel.today())) {
                throw Errors.badRequest("CHECK_IN_IN_PAST", "The check-in date has passed");
            }
            if (!stay.checkOut().isAfter(hotel.today())) {
                throw Errors.badRequest("CHECK_OUT_IN_PAST", "The check-out date must be after today");
            }
        }
        if (current.guestId() != stay.guestId()) requireGuest(stay.guestId());
        // Changing only the notes, rate or guest is allowed even if the room has since gone into maintenance.
        if (datesChange || roomChanges) requireFreeRoom(stay, hotel.today(), id);

        reservations.update(id, stay);
        audit.record(userId, "RESERVATION_UPDATED", "RESERVATION", id,
                "from %s to %s".formatted(describe(new ReservationRepository.Stay(current.guestId(), current.roomId(),
                        current.checkIn(), current.checkOut(), current.nightlyRateMinor(), null)), describe(stay)));
        return find(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation cancel(long userId, long id, String reason, int version) {
        lockEditable(id, version);
        if (reservations.hasOpenPaymentLink(id)) {
            throw Errors.conflict("PAYMENT_LINK_OPEN", "A payment link is open for this reservation. Cancel it first");
        }
        reservations.cancel(id, Text.optional(reason), userId, clock.instant());
        audit.record(userId, "RESERVATION_CANCELLED", "RESERVATION", id);
        return find(id);
    }

    /**
     * RESERVED to CHECKED_IN. Allowed from the check-in date until the day before the check-out date,
     * into a room that is clean and empty. Billing still starts on the booked check-in date; to waive
     * nights a late guest missed, move that date before checking in.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation checkIn(long userId, long id, int version) {
        HotelSettings hotel = settings.lockShared();
        Reservation current = lockInStatus(id, version, ReservationStatus.RESERVED);
        if (current.awaitingApproval()) {
            throw Errors.conflict("AWAITING_APPROVAL", "Approve this online booking before checking in");
        }
        if (hotel.today().isBefore(current.checkIn())) {
            throw Errors.conflict("CHECK_IN_TOO_EARLY", "The check-in date has not arrived. Change the dates first");
        }
        if (!hotel.today().isBefore(current.checkOut())) {
            throw Errors.conflict("CHECK_IN_TOO_LATE", "The stay has ended. Change the dates or cancel it");
        }
        var room = rooms.lockById(current.roomId()).orElseThrow(Errors::notFound);
        if (!room.active()) throw Errors.conflict("ROOM_UNAVAILABLE", "This room is deactivated");
        if (room.status() == RoomStatus.MAINTENANCE) {
            throw Errors.conflict("ROOM_IN_MAINTENANCE", "This room is under maintenance");
        }
        // For example, the previous guest has not checked out yet.
        if (reservations.isOccupied(room.id())) {
            throw Errors.conflict("ROOM_STILL_OCCUPIED", "Another guest has not checked out of this room");
        }
        if (room.status() == RoomStatus.DIRTY) {
            throw Errors.conflict("ROOM_NOT_CLEAN", "The room must be marked clean first");
        }
        if (reservations.isTaken(room.id(), current.checkIn(), current.checkOut(), hotel.today(), id)) {
            throw Errors.conflict("ROOM_NOT_AVAILABLE", "The room is already booked for some of these nights");
        }
        reservations.checkIn(id, userId, clock.instant());
        audit.record(userId, "CHECKED_IN", "RESERVATION", id, "room " + room.id());
        return find(id);
    }

    /**
     * Moves a checked-in guest's check-out date later, at the agreed rate. Also how an overdue stay
     * gets charged for its extra nights.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation extend(long userId, long id, LocalDate newCheckOut, int version) {
        HotelSettings hotel = settings.lockShared();
        Reservation current = lockInStatus(id, version, ReservationStatus.CHECKED_IN);
        if (!newCheckOut.isAfter(current.checkOut()) || newCheckOut.isBefore(hotel.today())) {
            throw Errors.badRequest("INVALID_EXTENSION",
                    "The new check-out date must be later than the current one, and not in the past");
        }
        if (ChronoUnit.DAYS.between(current.checkIn(), newCheckOut) > MAX_NIGHTS) {
            throw Errors.badRequest("STAY_TOO_LONG", "A stay is limited to " + MAX_NIGHTS + " nights");
        }
        var room = rooms.lockById(current.roomId()).orElseThrow(Errors::notFound);
        if (room.status() == RoomStatus.MAINTENANCE) {
            throw Errors.conflict("ROOM_IN_MAINTENANCE", "This room is under maintenance");
        }
        // Only the added nights need to be free.
        if (reservations.isTaken(room.id(), current.checkOut(), newCheckOut, hotel.today(), id)) {
            throw Errors.conflict("ROOM_NOT_AVAILABLE", "The room is already booked for some of these nights");
        }
        long total = Math.multiplyExact(ChronoUnit.DAYS.between(current.checkIn(), newCheckOut),
                current.nightlyRateMinor());
        reservations.extend(id, newCheckOut, total);
        audit.record(userId, "STAY_EXTENDED", "RESERVATION", id,
                "check-out %s -> %s".formatted(current.checkOut(), newCheckOut));
        return find(id);
    }

    /** What checking out now would charge. */
    public CheckOutQuote quote(long id) {
        Reservation current = find(id);
        if (current.status() != ReservationStatus.CHECKED_IN) throw invalidStatus();
        return CheckOutQuote.of(current, settings.get().today());
    }

    /**
     * CHECKED_IN to CHECKED_OUT, which is allowed with money still owed. The expected amounts are what
     * staff confirmed; if the charge or the balance has changed since (midnight passed, or a payment
     * arrived), nothing is saved.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Reservation checkOut(long userId, long id, long expectedTotalMinor, long expectedBalanceMinor,
                                int version) {
        HotelSettings hotel = settings.lockShared();
        Reservation current = lockInStatus(id, version, ReservationStatus.CHECKED_IN);
        var quote = CheckOutQuote.of(current, hotel.today());
        if (quote.finalTotalMinor() != expectedTotalMinor || quote.balanceMinor() != expectedBalanceMinor) {
            throw Errors.conflict("CHARGE_CHANGED", "The amount has changed. Review it again");
        }
        var room = rooms.lockById(current.roomId()).orElseThrow(Errors::notFound);
        reservations.checkOut(id, userId, clock.instant(), quote.chargedNights(), quote.finalTotalMinor());
        // A room under maintenance stays that way, so that it is not offered for booking again.
        if (room.status() == RoomStatus.CLEAN) rooms.markDirty(room.id());
        audit.record(userId, "CHECKED_OUT", "RESERVATION", id,
                "room %d, nights %d, total %d".formatted(room.id(), quote.chargedNights(), quote.finalTotalMinor()));
        return find(id);
    }

    private Reservation lockEditable(long id, int version) {
        return lockInStatus(id, version, ReservationStatus.RESERVED);
    }

    private Reservation lockInStatus(long id, int version, ReservationStatus required) {
        if (!reservations.lock(id)) throw Errors.notFound();
        Reservation current = find(id);
        if (current.version() != version) throw Errors.stale();
        if (current.status() != required) throw invalidStatus();
        return current;
    }

    private static RuntimeException invalidStatus() {
        return Errors.conflict("INVALID_STATUS_CHANGE", "The reservation's status does not allow this");
    }

    private void requireFreeRoom(ReservationRepository.Stay stay, LocalDate today, Long excludeId) {
        var room = rooms.lockById(stay.roomId())
                .orElseThrow(() -> Errors.badRequest("ROOM_UNAVAILABLE", "This room does not exist"));
        if (!room.active()) throw Errors.conflict("ROOM_UNAVAILABLE", "This room is deactivated");
        if (room.status() == RoomStatus.MAINTENANCE) {
            throw Errors.conflict("ROOM_IN_MAINTENANCE", "This room is under maintenance");
        }
        if (reservations.isTaken(stay.roomId(), stay.checkIn(), stay.checkOut(), today, excludeId)) {
            throw Errors.conflict("ROOM_NOT_AVAILABLE", "The room is already booked for some of these nights");
        }
    }

    static void requireValidDates(LocalDate checkIn, LocalDate checkOut, LocalDate today) {
        if (!checkOut.isAfter(checkIn)) {
            throw Errors.badRequest("INVALID_DATES", "Check-out must be after check-in");
        }
        if (ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS) {
            throw Errors.badRequest("STAY_TOO_LONG", "A stay is limited to " + MAX_NIGHTS + " nights");
        }
        if (checkIn.isAfter(today.plusYears(MAX_YEARS_AHEAD))) {
            throw Errors.badRequest("TOO_FAR_AHEAD", "Bookings open " + MAX_YEARS_AHEAD + " years ahead");
        }
    }

    private static void requireCurrency(HotelSettings hotel, String code) {
        if (!hotel.currencyCode().equals(code)) {
            throw Errors.conflict("CURRENCY_CHANGED", "The hotel's currency has changed. Reload and try again");
        }
    }

    private void requireGuest(long guestId) {
        if (jdbc.sql("SELECT COUNT(*) FROM guests WHERE id = ?").param(guestId).query(Long.class).single() == 0) {
            throw Errors.badRequest("GUEST_NOT_FOUND", "Choose a guest");
        }
    }

    private Reservation find(long id) {
        return reservations.findById(id).orElseThrow(Errors::notFound);
    }

    /** Ids, dates and money only: no guest details in the audit log. */
    private static String describe(ReservationRepository.Stay s) {
        return "guest %d, room %d, %s to %s at %d".formatted(
                s.guestId(), s.roomId(), s.checkIn(), s.checkOut(), s.nightlyRateMinor());
    }
}
