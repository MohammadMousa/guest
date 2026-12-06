package com.guest.report;

import com.guest.auth.Permission;
import com.guest.reservation.AvailabilityController;
import com.guest.settings.HotelSettings;
import com.guest.settings.SettingsRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class DashboardService {
    private static final int LIST_SIZE = 5;

    /**
     * @param available rooms vacant now with no booking tonight and not under maintenance
     * @param readyNow  the available rooms that are also clean
     */
    record Rooms(long total, long available, long readyNow, long occupied, long maintenance, long dirty) {}

    /** {@code expected} = {@code done} + {@code pending}. */
    record Movement(long expected, long done, long pending) {}

    record Counts(Movement arrivals, Movement departures, long overdueArrivals, long overdueStays,
                  long activeReservations, long upcomingReservations, long awaitingApproval) {}

    /** Names guests, so it is only for users who may see them. */
    record Lists(List<ReportRepository.ReservationRow> arrivals, List<ReportRepository.ReservationRow> departures,
                 List<ReportRepository.ReservationRow> overdueArrivals,
                 List<ReportRepository.ReservationRow> overdueStays,
                 List<ReportRepository.ReservationRow> upcoming, List<ReportRepository.ReservationRow> recent,
                 List<ReportRepository.ReservationRow> awaitingApproval) {}

    /** @param hotelTime the time on the hotel's clock, "HH:mm" */
    record Dashboard(LocalDate today, String hotelTime, Rooms rooms, Counts counts, Lists lists, Long paymentLinksToReview) {}

    private static final DateTimeFormatter HOUR_MINUTE = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private final ReportRepository reports;
    private final AvailabilityController availability;
    private final SettingsRepository settings;

    private final Clock clock;

    DashboardService(ReportRepository reports, AvailabilityController availability, SettingsRepository settings,
                     Clock clock) {
        this.clock = clock;
        this.reports = reports;
        this.availability = availability;
        this.settings = settings;
    }

    @Transactional(readOnly = true)
    public Dashboard today(Set<Permission> permissions) {
        HotelSettings hotel = settings.get();
        LocalDate today = hotel.today();
        var day = new DateRange(today, today, ZoneId.of(hotel.timeZone()));

        var arrivals = reports.arrivals(today);
        var departures = reports.departures(today, day.startInstant(), day.endInstant());
        var lateArrivals = reports.overdueArrivals(today);
        var lateStays = reports.overdueStays(today);
        var rooms = availability.todaySummary();
        var awaiting = reports.awaitingApproval();

        var counts = new Counts(movement(arrivals, "RESERVED"), movement(departures, "CHECKED_IN"),
                lateArrivals.size(), lateStays.size(), reports.countActive(), reports.countUpcoming(today),
                awaiting.size());
        Lists lists = permissions.contains(Permission.VIEW_GUESTS)
                ? new Lists(arrivals, departures, lateArrivals, lateStays, reports.upcoming(today, LIST_SIZE),
                reports.recent(LIST_SIZE), awaiting)
                : null;
        String hotelTime = HOUR_MINUTE.format(clock.instant().atZone(day.zone()));
        return new Dashboard(today, hotelTime,
                new Rooms(rooms.total(), rooms.available(), availability.readyNow(), reports.countOccupied(),
                        rooms.maintenance(), rooms.dirty()),
                counts, lists,
                permissions.contains(Permission.VIEW_PAYMENTS) ? reports.countLinksNeedingReview() : null);
    }

    private static Movement movement(List<ReportRepository.ReservationRow> rows, String pendingStatus) {
        long pending = rows.stream().filter(r -> r.status().equals(pendingStatus)).count();
        return new Movement(rows.size(), rows.size() - pending, pending);
    }
}
