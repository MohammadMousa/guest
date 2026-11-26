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

    /**
     * SQL for what reservation {@code r} costs: nothing if cancelled (there are no cancellation fees),
     * the final total once checked out, and otherwise the booked total.
     */
    public static final String CHARGE = "(CASE WHEN r.status = 'CANCELLED' THEN 0 "
            + "ELSE COALESCE(r.final_total_minor, r.total_minor) END)";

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

    /** Locks the reservation until the transaction ends, then reads its account. Use READ_COMMITTED. */
    public Optional<Account> lock(long reservationId) {
        jdbc.sql("SELECT id FROM reservations WHERE id = ? FOR UPDATE").param(reservationId)
                .query(Long.class).optional();
        return find(reservationId);
    }
}
