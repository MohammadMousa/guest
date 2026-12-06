package com.guest.reservation;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The charge for checking out today: the nights stayed, counted from the booked check-in date, at
 * least one and never more than booked. Extra nights are charged only after the stay is extended.
 *
 * @param finalTotalMinor the accommodation charge; {@code extrasMinor} comes on top of it
 * @param balanceMinor what would still be owed after check-out; negative if money is owed back
 * @param early   leaving before the booked check-out date
 * @param overdue past the booked check-out date, with the extra nights not charged
 */
public record CheckOutQuote(LocalDate today, long bookedNights, long chargedNights, long nightlyRateMinor,
                            long finalTotalMinor, long extrasMinor, long paidMinor, long balanceMinor,
                            boolean early, boolean overdue, int version) {

    static CheckOutQuote of(Reservation r, LocalDate today) {
        long stayed = ChronoUnit.DAYS.between(r.checkIn(), today);
        long charged = Math.clamp(stayed, 1, r.nights());
        long total = Math.multiplyExact(charged, r.nightlyRateMinor());
        long paid = r.money().paidMinor();
        long extras = r.money().extrasMinor();
        return new CheckOutQuote(today, r.nights(), charged, r.nightlyRateMinor(), total, extras, paid,
                total + extras - paid,
                today.isBefore(r.checkOut()),
                today.isAfter(r.checkOut()), r.version());
    }
}
