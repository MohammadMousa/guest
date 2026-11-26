package com.guest.reservation;

import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.room.RoomRepository;
import com.guest.room.RoomStatus;
import com.guest.settings.SettingsRepository;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

/** Availability is always worked out from reservations; no occupancy is stored on rooms. */
@RestController
@RequestMapping("/api/availability")
public class AvailabilityController {
    public enum OccupancyState { VACANT, RESERVED, OCCUPIED }

    /** Reservation and guest details are left out for users who may not see guests. */
    public record Booking(Long reservationId, String reservationNumber, String guestName, LocalDate checkIn,
                          LocalDate checkOut, boolean overdue) {}

    /** {@code room.status()} is the room's condition now; {@code occupancy} is for the chosen night. */
    public record RoomNight(RoomRepository.Room room, OccupancyState occupancy, boolean available, Booking booking) {}

    public record Summary(long total, long available, long reserved, long occupied, long maintenance, long dirty) {}

    public record Overview(LocalDate date, LocalDate today, Summary summary, List<RoomNight> rooms) {}

    private record Held(long roomId, long id, String number, String guest, LocalDate checkIn, LocalDate checkOut,
                        ReservationStatus status) {}

    private final RoomRepository rooms;
    private final SettingsRepository settings;
    private final JdbcClient jdbc;

    AvailabilityController(RoomRepository rooms, SettingsRepository settings, JdbcClient jdbc) {
        this.rooms = rooms;
        this.settings = settings;
        this.jdbc = jdbc;
    }

    /** Rooms that can be booked for every night in [checkIn, checkOut). */
    @Requires(Permission.VIEW_OPERATIONS)
    @GetMapping
    List<RoomRepository.Room> bookable(@RequestParam LocalDate checkIn, @RequestParam LocalDate checkOut,
                                       @RequestParam(required = false) Long roomTypeId,
                                       @RequestParam(required = false) Long excludeReservationId) {
        LocalDate today = settings.get().today();
        ReservationService.requireValidDates(checkIn, checkOut, today);
        Set<Long> taken = jdbc.sql("SELECT DISTINCT r.room_id FROM reservations r WHERE " + Occupancy.OVERLAPS
                        + " AND r.id <> :excludeId")
                .param("from", checkIn)
                .param("to", checkOut)
                .param("today", today)
                .param("excludeId", excludeReservationId == null ? -1L : excludeReservationId)
                .query(Long.class)
                .list()
                .stream()
                .collect(Collectors.toSet());
        return rooms.find(roomTypeId, null, false).stream()
                .filter(r -> r.status() != RoomStatus.MAINTENANCE && !taken.contains(r.id()))
                .toList();
    }

    @Requires(Permission.VIEW_OPERATIONS)
    @GetMapping("/overview")
    Overview overview(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
                      @RequestParam(required = false) LocalDate date,
                      @RequestParam(required = false) Long roomTypeId,
                      @RequestParam(required = false) RoomStatus status) {
        boolean names = user.role().permissions().contains(Permission.VIEW_GUESTS);
        return build(names, date, roomTypeId, status);
    }

    /** The same figures as today's overview, for the dashboard. */
    public Summary todaySummary() {
        return build(false, null, null, null).summary();
    }

    /** Rooms that could be checked into right now: counted as available today, and clean. */
    public long readyNow() {
        return build(false, null, null, null).rooms().stream()
                .filter(r -> r.available() && r.room().status() == RoomStatus.CLEAN)
                .count();
    }

    private Overview build(boolean names, LocalDate date, Long roomTypeId, RoomStatus status) {
        LocalDate today = settings.get().today();
        LocalDate night = date == null ? today : date;

        Map<Long, Held> held = new HashMap<>();
        // A checked-in guest comes last, so it wins if an overdue stay meets a booking for tonight.
        // Looking at today, a guest who is still checked in occupies the room even on the day they are due out.
        String present = night.equals(today) ? " OR r.status = 'CHECKED_IN'" : "";
        jdbc.sql("SELECT r.room_id, r.id, r.reservation_number, g.full_name, r.check_in, r.check_out, r.status "
                        + "FROM reservations r JOIN guests g ON g.id = r.guest_id WHERE (" + Occupancy.OVERLAPS + ")"
                        + present + " ORDER BY r.status = 'CHECKED_IN', r.id")
                .param("from", night)
                .param("to", night.plusDays(1))
                .param("today", today)
                .query((rs, i) -> new Held(rs.getLong("room_id"), rs.getLong("id"), rs.getString("reservation_number"),
                        rs.getString("full_name"), rs.getObject("check_in", LocalDate.class),
                        rs.getObject("check_out", LocalDate.class), ReservationStatus.valueOf(rs.getString("status"))))
                .list()
                .forEach(h -> held.put(h.roomId(), h));

        List<RoomNight> result = rooms.find(roomTypeId, status, false).stream().map(room -> {
            Held h = held.get(room.id());
            OccupancyState state = h == null ? OccupancyState.VACANT
                    : h.status() == ReservationStatus.CHECKED_IN ? OccupancyState.OCCUPIED : OccupancyState.RESERVED;
            Booking booking = h == null ? null : new Booking(
                    names ? h.id() : null, names ? h.number() : null, names ? h.guest() : null,
                    h.checkIn(), h.checkOut(),
                    h.status() == ReservationStatus.CHECKED_IN && h.checkOut().isBefore(today));
            boolean available = state == OccupancyState.VACANT && room.status() != RoomStatus.MAINTENANCE
                    && !night.isBefore(today);
            return new RoomNight(room, state, available, booking);
        }).toList();

        var summary = new Summary(result.size(),
                result.stream().filter(RoomNight::available).count(),
                result.stream().filter(r -> r.occupancy() == OccupancyState.RESERVED).count(),
                result.stream().filter(r -> r.occupancy() == OccupancyState.OCCUPIED).count(),
                result.stream().filter(r -> r.room().status() == RoomStatus.MAINTENANCE).count(),
                result.stream().filter(r -> r.room().status() == RoomStatus.DIRTY).count());
        return new Overview(night, today, summary, result);
    }
}
