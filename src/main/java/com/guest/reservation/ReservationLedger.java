package com.guest.reservation;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What a reservation costs and what has been paid. The only definition of both. */
@Component
public class ReservationLedger {

    /** A negative balance means money is owed back to the guest. */
    public record Account(String reservationNumber, long chargeMinor, long paidMinor) {
        public long balanceMinor() { return chargeMinor - paidMinor; }
    }

    /** SQL for the extras on reservation {@code r}'s bill (room service, laundry...), less voided ones. */
    public static final String EXTRAS = "(SELECT COALESCE(SUM(c.amount_minor), 0) FROM charges c "
            + "WHERE c.reservation_id = r.id AND c.voided_at IS NULL)";

    /**
     * SQL for what reservation {@code r} costs: nothing if cancelled (there are no cancellation fees),
     * otherwise the accommodation (the final total once checked out, else the booked total) plus extras.
     */
    public static final String CHARGE = "(CASE WHEN r.status = 'CANCELLED' THEN 0 "
            + "ELSE COALESCE(r.final_total_minor, r.total_minor) + " + EXTRAS + " END)";

    /** SQL for what has been paid: payments less reversals and refunds. */
    public static final String PAID =
            "(SELECT COALESCE(SUM(p.amount_minor), 0) FROM payments p WHERE p.reservation_id = r.id)";

    private final JdbcClient jdbc;

    ReservationLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Account> find(long reservationId) {
        return jdbc.sql("SELECT r.reservation_number, " + CHARGE + " AS charge_minor, " + PAID + " AS paid_minor "
                        + "FROM reservations r WHERE r.id = ?")
                .param(reservationId)
                .query((rs, i) -> new Account(rs.getString(1), rs.getLong(2), rs.getLong(3)))
                .optional();
    }

    /**
     * An online booking waiting for approval becomes approved once it is paid in full. Call it after
     * recording a payment, in the same transaction.
     */
    public void approveIfPaid(long reservationId) {
        jdbc.sql("UPDATE reservations r SET r.approval = 'APPROVED', r.approved_at = CURRENT_TIMESTAMP(6), "
                        + "r.version = r.version + 1 WHERE r.id = ? AND r.status = 'RESERVED' "
                        + "AND r.approval = 'PENDING' AND " + PAID + " >= " + CHARGE)
                .param(reservationId)
                .update();
    }

    /** Locks the reservation until the transaction ends, then reads its account. Use READ_COMMITTED. */
    public Optional<Account> lock(long reservationId) {
        jdbc.sql("SELECT id FROM reservations WHERE id = ? FOR UPDATE").param(reservationId)
                .query(Long.class).optional();
        return find(reservationId);
    }
}
