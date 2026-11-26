package com.guest.payment;

import com.guest.payment.gateway.Provider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
class PaymentLinkRepository {
    private static final String SELECT = "SELECT * FROM payment_links";

    private final JdbcClient jdbc;

    PaymentLinkRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<PaymentLink.Internal> findById(long id) {
        return jdbc.sql(SELECT + " WHERE id = ?").param(id).query((rs, i) -> map(rs)).optional();
    }

    Optional<PaymentLink.Internal> lock(long id) {
        return jdbc.sql(SELECT + " WHERE id = ? FOR UPDATE").param(id).query((rs, i) -> map(rs)).optional();
    }

    /** Newest first. */
    List<PaymentLink> forReservation(long reservationId) {
        return jdbc.sql(SELECT + " WHERE reservation_id = ? ORDER BY id DESC LIMIT 10")
                .param(reservationId).query((rs, i) -> map(rs).link()).list();
    }

    boolean hasOpenLink(long reservationId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM payment_links WHERE reservation_id = ? "
                        + "AND status IN ('CREATING', 'PENDING'))")
                .param(reservationId).query(Boolean.class).single();
    }

    long insert(long reservationId, Provider provider, long amountMinor, String currency, String merchantReference,
                long userId, Instant now, Instant expiresAt) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO payment_links (reservation_id, provider, amount_minor, currency_code, status, "
                        + "merchant_reference, created_by, created_at, expires_at, next_check_at) "
                        + "VALUES (?, ?, ?, ?, 'CREATING', ?, ?, ?, ?, ?)")
                .params(reservationId, provider.name(), amountMinor, currency, merchantReference, userId,
                        Timestamp.from(now), Timestamp.from(expiresAt), Timestamp.from(now))
                .update(keys);
        return keys.getKey().longValue();
    }

    void opened(long id, String gatewayReference, String url, Instant nextCheck) {
        jdbc.sql("UPDATE payment_links SET status = 'PENDING', gateway_reference = ?, url = ?, next_check_at = ? "
                        + "WHERE id = ? AND status = 'CREATING'")
                .params(gatewayReference, url, Timestamp.from(nextCheck), id)
                .update();
    }

    /** {@code watchUntil} null means the gateway will take no more money for this link, or it is settled. */
    void setStatus(long id, LinkStatus status, String detail, Instant watchUntil) {
        jdbc.sql("UPDATE payment_links SET status = ?, detail = ?, watch_until = ? WHERE id = ?")
                .params(status.name(), detail, watchUntil == null ? null : Timestamp.from(watchUntil), id)
                .update();
    }

    void scheduleNextCheck(long id, Instant at) {
        jdbc.sql("UPDATE payment_links SET next_check_at = ? WHERE id = ?").params(Timestamp.from(at), id).update();
    }

    List<Long> due(Instant now, int limit) {
        return jdbc.sql("SELECT id FROM payment_links WHERE next_check_at <= ? AND (status = 'PENDING' "
                        + "OR (status IN ('CANCELLED', 'EXPIRED') AND watch_until > ?)) ORDER BY next_check_at LIMIT ?")
                .params(Timestamp.from(now), Timestamp.from(now), limit)
                .query(Long.class).list();
    }

    /** A link left half-made by a crash was never shown to anyone. */
    void failAbandoned(Instant createdBefore) {
        jdbc.sql("UPDATE payment_links SET status = 'FAILED', detail = 'Not completed' "
                        + "WHERE status = 'CREATING' AND created_at < ?")
                .param(Timestamp.from(createdBefore)).update();
    }

    private static PaymentLink.Internal map(ResultSet rs) throws SQLException {
        LinkStatus status = LinkStatus.valueOf(rs.getString("status"));
        Timestamp watch = rs.getTimestamp("watch_until");
        boolean stillPayable = watch != null && (status == LinkStatus.CANCELLED || status == LinkStatus.EXPIRED);
        var link = new PaymentLink(rs.getLong("id"), rs.getLong("reservation_id"),
                Provider.valueOf(rs.getString("provider")), rs.getLong("amount_minor"),
                rs.getString("currency_code"), status,
                status == LinkStatus.PENDING ? rs.getString("url") : null, rs.getString("detail"), stillPayable,
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("expires_at").toInstant());
        return new PaymentLink.Internal(link, rs.getString("merchant_reference"), rs.getString("gateway_reference"),
                rs.getLong("created_by"), watch == null ? null : watch.toInstant());
    }
}
