package com.guest.report;

import java.time.LocalDate;
import java.util.List;

/**
 * Revenue and payments are two different things and are never added together. Revenue is what
 * completed stays came to, by check-out date, paid or not. Payments are money that moved, by payment
 * date, whatever the stay's state. A booking that has not been completed is neither.
 */
record FinancialReport(LocalDate from, LocalDate to, Revenue revenue, Payments payments, Balances balances,
                       List<Day> days) {

    /** {@code totalMinor} = accommodation + extras (room service, laundry...) of the completed stays. */
    record Revenue(long totalMinor, long stays, long nights, long accommodationMinor, long extrasMinor) {}

    /** {@code netMinor} = received - refunded - reversed. */
    record Payments(long receivedMinor, long refundedMinor, long reversedMinor, long netMinor,
                    List<Method> byMethod) {}

    record Method(String method, long receivedMinor, long refundedMinor, long reversedMinor, long netMinor) {}

    record Bucket(long reservations, long amountMinor) {}

    /**
     * As things stand now, whatever the date range. The groups are never netted against each other.
     *
     * @param checkedOut owed by guests who have left
     * @param inHouse    still to be paid by guests staying now, on their booked total
     * @param upcoming   unpaid on bookings that have not started: not yet owed
     * @param refundsDue money owed back to guests, as a positive amount
     */
    record Balances(Bucket checkedOut, Bucket inHouse, Bucket upcoming, Bucket refundsDue) {}

    /** Only days with revenue or money moved. */
    record Day(LocalDate date, long revenueMinor, long netPaymentsMinor) {}
}
