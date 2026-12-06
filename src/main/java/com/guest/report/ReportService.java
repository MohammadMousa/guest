package com.guest.report;

import com.guest.settings.HotelSettings;
import com.guest.settings.SettingsRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Each report is read in one transaction, so under MySQL's default isolation all its figures come
 * from the same moment and add up.
 */
@Service
class ReportService {
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);

    private final ReportRepository reports;
    private final SettingsRepository settings;

    ReportService(ReportRepository reports, SettingsRepository settings) {
        this.reports = reports;
        this.settings = settings;
    }

    @Transactional(readOnly = true)
    public FinancialReport financial(LocalDate from, LocalDate to) {
        DateRange range = range(from, to);
        var stays = reports.completedStays(range);
        var methods = reports.paymentsByMethod(range).stream()
                .map(m -> new FinancialReport.Method(m.method(), m.receivedMinor(), m.refundedMinor(),
                        m.reversedMinor(), m.receivedMinor() - m.refundedMinor() - m.reversedMinor()))
                .toList();
        long received = methods.stream().mapToLong(FinancialReport.Method::receivedMinor).sum();
        long refunded = methods.stream().mapToLong(FinancialReport.Method::refundedMinor).sum();
        long reversed = methods.stream().mapToLong(FinancialReport.Method::reversedMinor).sum();

        var days = new TreeMap<LocalDate, long[]>();
        stays.forEach(s -> days.computeIfAbsent(s.checkedOutAt().atZone(range.zone()).toLocalDate(),
                d -> new long[2])[0] += s.amountMinor());
        reports.netPaymentsByDay(range)
                .forEach(p -> days.computeIfAbsent(p.date(), d -> new long[2])[1] += p.amountMinor());

        var open = reports.openBalances();
        return new FinancialReport(range.from(), range.to(),
                new FinancialReport.Revenue(stays.stream().mapToLong(ReportRepository.CompletedStay::amountMinor).sum(),
                        stays.size(), stays.stream().mapToLong(ReportRepository.CompletedStay::nights).sum(),
                        stays.stream().mapToLong(ReportRepository.CompletedStay::accommodationMinor).sum(),
                        stays.stream().mapToLong(ReportRepository.CompletedStay::extrasMinor).sum()),
                new FinancialReport.Payments(received, refunded, reversed, received - refunded - reversed, methods),
                new FinancialReport.Balances(
                        bucket(open, b -> b.balanceMinor() > 0 && b.status().equals("CHECKED_OUT")),
                        bucket(open, b -> b.balanceMinor() > 0 && b.status().equals("CHECKED_IN")),
                        bucket(open, b -> b.balanceMinor() > 0 && b.status().equals("RESERVED")),
                        bucket(open, b -> b.balanceMinor() < 0)),
                days.entrySet().stream()
                        .map(e -> new FinancialReport.Day(e.getKey(), e.getValue()[0], e.getValue()[1]))
                        .toList());
    }

    /** {@code checkedOutLocal} is the hotel's wall clock, as yyyy-MM-dd HH:mm. */
    record Stay(long id, String reservationNumber, String guestName, String roomNumber, String checkedOutLocal,
                int nights, long amountMinor) {}

    @Transactional(readOnly = true)
    public List<Stay> completedStays(LocalDate from, LocalDate to) {
        DateRange range = range(from, to);
        return reports.completedStays(range).stream()
                .map(s -> new Stay(s.id(), s.reservationNumber(), s.guestName(), s.roomNumber(),
                        LOCAL.format(s.checkedOutAt().atZone(range.zone())), s.nights(), s.amountMinor()))
                .toList();
    }

    private DateRange range(LocalDate from, LocalDate to) {
        HotelSettings hotel = settings.get();
        return DateRange.of(from, to, hotel.today(), ZoneId.of(hotel.timeZone()));
    }

    private static FinancialReport.Bucket bucket(List<ReportRepository.BalanceRow> rows,
                                                 Predicate<ReportRepository.BalanceRow> wanted) {
        var matching = rows.stream().filter(wanted).toList();
        return new FinancialReport.Bucket(matching.size(),
                matching.stream().mapToLong(b -> Math.abs(b.balanceMinor())).sum());
    }
}
