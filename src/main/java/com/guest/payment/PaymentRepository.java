package com.guest.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** Insert and read only. There is deliberately no update or delete. */
@Repository
class PaymentRepository {
    record NewPayment(long reservationId, PaymentType type, long amountMinor, PaymentMethod method, String source,
                      LocalDate paymentDate, String reference, String notes, Long correctsId, String gatewayReference,
                      String requestKey, long recordedBy) {}

    record Filter(Long reservationId, LocalDate from, LocalDate to, PaymentMethod method) {}

    record Totals(long count, long receivedMinor, long returnedMinor, long reversedMinor) {}

    private static final String FROM = " FROM payments p JOIN reservations r ON r.id = p.reservation_id "
            + "JOIN guests g ON g.id = r.guest_id JOIN users u ON u.id = p.recorded_by";

    private static final String SELECT = "SELECT p.*, r.reservation_number, g.full_name AS guest_name, "
            + "u.full_name AS recorded_by_name, "
            + "(SELECT COALESCE(SUM(c.amount_minor), 0) FROM payments c WHERE c.corrects_id = p.id) AS corrected_minor"
            + FROM;

    private final JdbcClient jdbc;

    PaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long insert(NewPayment p) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO payments (reservation_id, type, amount_minor, method, source, payment_date, "
                        + "reference, notes, corrects_id, gateway_reference, request_key, recorded_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(p.reservationId(), p.type().name(), p.amountMinor(), p.method().name(), p.source(),
                        p.paymentDate(), p.reference(), p.notes(), p.correctsId(), p.gatewayReference(),
                        p.requestKey(), p.recordedBy())
                .update(keys);
        return keys.getKey().longValue();
    }

    Optional<Payment> findById(long id) {
        return jdbc.sql(SELECT + " WHERE p.id = ?").param(id).query((rs, i) -> map(rs)).optional();
    }

    Optional<Payment> findByRequestKey(String key) {
        return jdbc.sql(SELECT + " WHERE p.request_key = ?").param(key).query((rs, i) -> map(rs)).optional();
    }

    List<Payment> forReservation(long reservationId) {
        return jdbc.sql(SELECT + " WHERE p.reservation_id = ? ORDER BY p.id")
                .param(reservationId).query((rs, i) -> map(rs)).list();
    }

    /** Newest first. */
    List<Payment> search(Filter filter, int limit, long offset) {
        var params = new HashMap<String, Object>();
        String where = where(filter, params);
        params.put("limit", limit);
        params.put("offset", offset);
        return jdbc.sql(SELECT + where + " ORDER BY p.payment_date DESC, p.id DESC LIMIT :limit OFFSET :offset")
                .params(params).query((rs, i) -> map(rs)).list();
    }

    Totals totals(Filter filter) {
        var params = new HashMap<String, Object>();
        String where = where(filter, params);
        return jdbc.sql("SELECT COUNT(*), "
                        + "COALESCE(SUM(CASE WHEN p.type = 'PAYMENT' THEN p.amount_minor END), 0), "
                        + "COALESCE(-SUM(CASE WHEN p.type = 'REFUND' THEN p.amount_minor END), 0), "
                        + "COALESCE(-SUM(CASE WHEN p.type = 'REVERSAL' THEN p.amount_minor END), 0)" + FROM + where)
                .params(params)
                .query((rs, i) -> new Totals(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)))
                .single();
    }

    private static String where(Filter f, Map<String, Object> params) {
        var conditions = new ArrayList<String>();
        if (f.reservationId() != null) {
            conditions.add("p.reservation_id = :reservationId");
            params.put("reservationId", f.reservationId());
        }
        if (f.from() != null) {
            conditions.add("p.payment_date >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            conditions.add("p.payment_date <= :to");
            params.put("to", f.to());
        }
        if (f.method() != null) {
            conditions.add("p.method = :method");
            params.put("method", f.method().name());
        }
        return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
    }

    private static Payment map(ResultSet rs) throws SQLException {
        PaymentType type = PaymentType.valueOf(rs.getString("type"));
        long amount = rs.getLong("amount_minor");
        long corrected = rs.getLong("corrected_minor");
        long corrects = rs.getLong("corrects_id");
        Long correctsId = rs.wasNull() ? null : corrects;
        String source = rs.getString("source");
        long refundable = type == PaymentType.PAYMENT ? amount + corrected : 0;
        return new Payment(rs.getLong("id"), rs.getLong("reservation_id"), rs.getString("reservation_number"),
                rs.getString("guest_name"), type, amount, PaymentMethod.valueOf(rs.getString("method")), source,
                rs.getObject("payment_date", LocalDate.class), rs.getString("reference"), rs.getString("notes"),
                correctsId, rs.getString("recorded_by_name"), refundable,
                type == PaymentType.PAYMENT && corrected == 0 && source.equals("MANUAL"));
    }
}
