package com.guest.report;

import com.guest.common.Errors;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** Both days included, in the hotel's time zone. */
record DateRange(LocalDate from, LocalDate to, ZoneId zone) {
    static final int MAX_DAYS = 366;

    /** With nothing given: this month so far. */
    static DateRange of(LocalDate from, LocalDate to, LocalDate today, ZoneId zone) {
        LocalDate end = to != null ? to : today;
        LocalDate start = from != null ? from : end.withDayOfMonth(1);
        if (start.isAfter(end) || ChronoUnit.DAYS.between(start, end) >= MAX_DAYS
                || start.getYear() < 2000 || end.getYear() > 2100) {
            throw Errors.badRequest("INVALID_DATE_RANGE", "Choose a range of up to " + MAX_DAYS + " days");
        }
        return new DateRange(start, end, zone);
    }

    /** The first instant of the range. */
    Instant startInstant() { return from.atStartOfDay(zone).toInstant(); }

    /** The first instant after the range. */
    Instant endInstant() { return to.plusDays(1).atStartOfDay(zone).toInstant(); }
}
