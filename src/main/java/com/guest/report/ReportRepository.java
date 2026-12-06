package com.guest.report;

import com.guest.reservation.ReservationLedger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only queries. Every figure comes from the records themselves; nothing is stored in advance. */
@Repository
class ReportRepository {
    record ReservationRow(long id, String reservationNumber, String guestName, String roomNumber, LocalDate checkIn,
                          LocalDate checkOut, String status, long createdMinutesAgo) {}

    /** {@code amountMinor} = accommodation + extras. */
    record CompletedStay(long id, String reservationNumber, String guestName, String roomNumber, Instant checkedOutAt,
                         int nights, long accommodationMinor, long extrasMinor) {
        long amountMinor() { return accommodationMinor + extrasMinor; }
    }

    record BalanceRow(long id, String reservationNumber, String guestName, String roomNumber, LocalDate checkIn,
                      LocalDate checkOut, String status, long chargeMinor, long paidMinor, long balanceMinor) {}

    record MethodTotal(String method, long receivedMinor, long refundedMinor, long reversedMinor) {}

    record DayAmount(LocalDate date, long amountMinor) {}

    private static final String JOINS = " FROM reservations r JOIN guests g ON g.id = r.guest_id "
            + "JOIN rooms m ON m.id = r.room_id ";

    private static final String ROW = "SELECT r.id, r.reservation_number, g.full_name, m.room_number, r.check_in, "
            + "r.check_out, r.status, "
            // Measured by the database, which also stamped created_at. TIMESTAMPDIFF counts whole minutes only.
            + "GREATEST(0, TIMESTAMPDIFF(MINUTE, r.created_at, CURRENT_TIMESTAMP(6)))" + JOINS;

    private final JdbcClient jdbc;

    ReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- the day at the desk ----------

    /** Booked to arrive today, whether or not they have arrived. */
    List<ReservationRow> arrivals(LocalDate today) {
        return rows("WHERE r.check_in = :today AND r.status <> 'CANCELLED' "
                + "ORDER BY r.status <> 'RESERVED', m.room_number", today);
    }

    /**
     * Due to leave today and still here, plus everyone who has checked out today, early or not.
     * Guests who should have left before today are listed as overdue instead.
     */
    List<ReservationRow> departures(LocalDate today, Instant dayStart, Instant dayEnd) {
        return jdbc.sql(ROW + "WHERE (r.status = 'CHECKED_IN' AND r.check_out = :today) "
                        + "OR (r.status = 'CHECKED_OUT' AND r.checked_out_at >= :start AND r.checked_out_at < :end) "
                        + "ORDER BY r.status <> 'CHECKED_IN', m.room_number")
                .param("today", today)
                .param("start", Timestamp.from(dayStart))
                .param("end", Timestamp.from(dayEnd))
                .query((rs, i) -> row(rs))
                .list();
    }

    /** Booked to arrive before today and neither checked in nor cancelled. */
    List<ReservationRow> overdueArrivals(LocalDate today) {
        return rows("WHERE r.status = 'RESERVED' AND r.check_in < :today ORDER BY r.check_in, r.id", today);
    }

    /** Still checked in after the check-out date. */
    List<ReservationRow> overdueStays(LocalDate today) {
        return rows("WHERE r.status = 'CHECKED_IN' AND r.check_out < :today ORDER BY r.check_out, r.id", today);
    }

    List<ReservationRow> upcoming(LocalDate today, int limit) {
        return rows("WHERE r.status = 'RESERVED' AND r.check_in > :today ORDER BY r.check_in, r.id LIMIT " + limit,
                today);
    }

    /** The latest bookings made, whatever has happened to them since. */
    List<ReservationRow> recent(int limit) {
        return jdbc.sql(ROW + "ORDER BY r.id DESC LIMIT " + limit).query((rs, i) -> row(rs)).list();
    }

    long countActive() {
        return count("SELECT COUNT(*) FROM reservations WHERE status IN ('RESERVED', 'CHECKED_IN')");
    }

    long countUpcoming(LocalDate today) {
        return jdbc.sql("SELECT COUNT(*) FROM reservations WHERE status = 'RESERVED' AND check_in > ?")
                .param(today).query(Long.class).single();
    }

    long countOccupied() {
        return count("SELECT COUNT(*) FROM reservations WHERE status = 'CHECKED_IN'");
    }

    /** Online bookings waiting for the hotel's approval, soonest arrival first. */
    List<ReservationRow> awaitingApproval() {
        return jdbc.sql(ROW + "WHERE r.status = 'RESERVED' AND r.approval = 'PENDING' ORDER BY r.check_in, r.id")
                .query((rs, i) -> row(rs)).list();
    }

    long countLinksNeedingReview() {
        return count("SELECT COUNT(*) FROM payment_links WHERE status = 'NEEDS_REVIEW'");
    }

    // ---------- money ----------

    /** Completed stays, by the moment of check-out. Only these are revenue. */
    List<CompletedStay> completedStays(DateRange range) {
        return jdbc.sql("SELECT r.id, r.reservation_number, g.full_name, m.room_number, r.checked_out_at, "
                        + "r.charged_nights, r.final_total_minor, " + ReservationLedger.EXTRAS + JOINS
                        + "WHERE r.status = 'CHECKED_OUT' AND r.checked_out_at >= ? AND r.checked_out_at < ? "
                        + "ORDER BY r.checked_out_at, r.id")
                .params(Timestamp.from(range.startInstant()), Timestamp.from(range.endInstant()))
                .query((rs, i) -> new CompletedStay(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant(), rs.getInt(6), rs.getLong(7), rs.getLong(8)))
                .list();
    }

    /** Money that moved, by payment date. */
    List<MethodTotal> paymentsByMethod(DateRange range) {
        return jdbc.sql("SELECT method, "
                        + "COALESCE(SUM(CASE WHEN type = 'PAYMENT' THEN amount_minor END), 0), "
                        + "COALESCE(-SUM(CASE WHEN type = 'REFUND' THEN amount_minor END), 0), "
                        + "COALESCE(-SUM(CASE WHEN type = 'REVERSAL' THEN amount_minor END), 0) "
                        + "FROM payments WHERE payment_date BETWEEN ? AND ? GROUP BY method ORDER BY method")
                .params(range.from(), range.to())
                .query((rs, i) -> new MethodTotal(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)))
                .list();
    }

    /** Payments less refunds and reversals, per day that had any. */
    List<DayAmount> netPaymentsByDay(DateRange range) {
        return jdbc.sql("SELECT payment_date, SUM(amount_minor) FROM payments "
                        + "WHERE payment_date BETWEEN ? AND ? GROUP BY payment_date")
                .params(range.from(), range.to())
                .query((rs, i) -> new DayAmount(rs.getObject(1, LocalDate.class), rs.getLong(2)))
                .list();
    }

    /** Every reservation whose account is not settled, as things stand now. */
    List<BalanceRow> openBalances() {
        return jdbc.sql("SELECT * FROM (SELECT r.id, r.reservation_number, g.full_name, m.room_number, r.check_in, "
                        + "r.check_out, r.status, " + ReservationLedger.CHARGE + " AS charge_minor, "
                        + ReservationLedger.PAID + " AS paid_minor" + JOINS + ") a "
                        + "WHERE a.charge_minor <> a.paid_minor ORDER BY a.check_out, a.id")
                .query((rs, i) -> new BalanceRow(rs.getLong("id"), rs.getString("reservation_number"),
                        rs.getString("full_name"), rs.getString("room_number"),
                        rs.getObject("check_in", LocalDate.class), rs.getObject("check_out", LocalDate.class),
                        rs.getString("status"), rs.getLong("charge_minor"), rs.getLong("paid_minor"),
                        rs.getLong("charge_minor") - rs.getLong("paid_minor")))
                .list();
    }

    private List<ReservationRow> rows(String where, LocalDate today) {
        return jdbc.sql(ROW + where).param("today", today).query((rs, i) -> row(rs)).list();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private static ReservationRow row(ResultSet rs) throws SQLException {
        return new ReservationRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getString(7), rs.getLong(8));
    }
}
