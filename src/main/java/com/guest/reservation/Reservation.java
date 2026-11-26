package com.guest.reservation;

import java.time.Instant;
import java.time.LocalDate;

public record Reservation(long id, String reservationNumber, long guestId, String guestName, String guestPhone,
                          long roomId, String roomNumber, LocalDate checkIn, LocalDate checkOut, long nights,
                          long nightlyRateMinor, long totalMinor, ReservationStatus status, String notes,
                          String cancelReason, Instant cancelledAt, String cancelledBy, String createdBy,
                          Instant createdAt, Instant updatedAt, int version, Stayed stayed, Money money) {

    /** From the ledger; a negative balance means money is owed back to the guest. */
    public record Money(long chargeMinor, long paidMinor, long balanceMinor) {}

    /**
     * What happened at the desk; every field is null until it happens. The "Local" times are the
     * hotel's wall clock, as yyyy-MM-dd HH:mm. The final figures are set at check-out.
     */
    public record Stayed(Instant checkedInAt, String checkedInLocal, String checkedInBy, Instant checkedOutAt,
                         String checkedOutLocal, String checkedOutBy, Integer chargedNights,
                         Long finalTotalMinor) {}
}
