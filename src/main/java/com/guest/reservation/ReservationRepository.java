package com.guest.reservation;

import com.guest.common.Text;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
class ReservationRepository {
    record Stay(long guestId, long roomId, LocalDate checkIn, LocalDate checkOut, long nightlyRateMinor, String notes) {
        long nights() { return ChronoUnit.DAYS.between(checkIn, checkOut); }
        long totalMinor() { return Math.multiplyExact(nights(), nightlyRateMinor); }
    }

    record Filter(ReservationStatus status, Long guestId, Long roomId, String query, LocalDate from, LocalDate to,
                  boolean awaitingApproval) {
        Filter(ReservationStatus status, Long guestId, Long roomId, String query, LocalDate from, LocalDate to) {
            this(status, guestId, roomId, query, from, to, false);
        }
    }

    private static final String FROM = " FROM reservations r "
            + "JOIN guests g ON g.id = r.guest_id JOIN rooms m ON m.id = r.room_id "
            + "JOIN users cu ON cu.id = r.created_by LEFT JOIN users xu ON xu.id = r.cancelled_by "
            + "LEFT JOIN users iu ON iu.id = r.checked_in_by LEFT JOIN users ou ON ou.id = r.checked_out_by "
            + "LEFT JOIN users au ON au.id = r.approved_by CROSS JOIN hotel_settings hs";

    private static final String SELECT = "SELECT r.*, g.full_name AS guest_name, g.phone AS guest_phone, "
            + "m.room_number, cu.full_name AS created_by_name, xu.full_name AS cancelled_by_name, "
            + "iu.full_name AS checked_in_by_name, ou.full_name AS checked_out_by_name, "
            + "au.full_name AS approved_by_name, hs.time_zone, " + ReservationLedger.EXTRAS + " AS extras_minor, "
            + ReservationLedger.CHARGE + " AS charge_minor, " + ReservationLedger.PAID + " AS paid_minor" + FROM;

    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);

    private final JdbcClient jdbc;

    ReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Reservation> findById(long id) {
        return jdbc.sql(SELECT + " WHERE r.id = ?").param(id).query((rs, i) -> map(rs)).optional();
    }

    /** Holds the reservation's own row until the transaction ends. */
    boolean lock(long id) {
        return jdbc.sql("SELECT id FROM reservations WHERE id = ? FOR UPDATE").param(id)
                .query(Long.class).optional().isPresent();
    }

    /** Newest arrivals first. */
    List<Reservation> search(Filter filter, int limit, long offset) {
        var params = new HashMap<String, Object>();
        String where = where(filter, params);
        params.put("limit", limit);
        params.put("offset", offset);
        return jdbc.sql(SELECT + where + " ORDER BY r.check_in DESC, r.id DESC LIMIT :limit OFFSET :offset")
                .params(params)
                .query((rs, i) -> map(rs))
                .list();
    }

    long count(Filter filter) {
        var params = new HashMap<String, Object>();
        String where = where(filter, params);
        return jdbc.sql("SELECT COUNT(*)" + FROM + where).params(params).query(Long.class).single();
    }

    private static String where(Filter f, Map<String, Object> params) {
        var conditions = new ArrayList<String>();
        if (f.status() != null) {
            conditions.add("r.status = :status");
            params.put("status", f.status().name());
        }
        if (f.awaitingApproval()) conditions.add("r.status = 'RESERVED' AND r.approval = 'PENDING'");
        if (f.guestId() != null) {
            conditions.add("r.guest_id = :guestId");
            params.put("guestId", f.guestId());
        }
        if (f.roomId() != null) {
            conditions.add("r.room_id = :roomId");
            params.put("roomId", f.roomId());
        }
        // Stays with at least one night in [from, to).
        if (f.from() != null) {
            conditions.add("r.check_out > :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            conditions.add("r.check_in < :to");
            params.put("to", f.to());
        }
        if (f.query() != null && !f.query().isBlank()) {
            String term = f.query().strip();
            String match = "r.reservation_number LIKE :term OR g.full_name LIKE :term";
            params.put("term", Text.likeContains(term));
            String digits = Text.digits(term);
            if (!digits.isEmpty() && term.codePoints().allMatch(c -> Character.isDigit(c) || " +-()".indexOf(c) >= 0)) {
                match += " OR g.phone_digits LIKE :digits";
                params.put("digits", Text.likeContains(digits));
            }
            conditions.add("(" + match + ")");
        }
        return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
    }

    /** Active reservations of the room that are not over yet, soonest first. */
    List<Reservation> openForRoom(long roomId, LocalDate today) {
        return jdbc.sql(SELECT + " WHERE r.room_id = :roomId AND r.status IN ('RESERVED', 'CHECKED_IN') "
                        + "AND (r.status = 'CHECKED_IN' OR r.check_out > :today) ORDER BY r.check_in, r.id")
                .param("roomId", roomId)
                .param("today", today)
                .query((rs, i) -> map(rs))
                .list();
    }

    /**
     * Must run after the room is locked, in a READ_COMMITTED transaction; otherwise two requests
     * could both see the room as free.
     */
    boolean isTaken(long roomId, LocalDate from, LocalDate to, LocalDate today, Long excludeId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM reservations r WHERE r.room_id = :roomId AND "
                        + Occupancy.OVERLAPS + " AND r.id <> :excludeId)")
                .param("roomId", roomId)
                .param("from", from)
                .param("to", to)
                .param("today", today)
                .param("excludeId", excludeId == null ? -1L : excludeId)
                .query(Boolean.class)
                .single();
    }

    long insert(Stay s, long createdBy) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO reservations (guest_id, room_id, check_in, check_out, nightly_rate_minor, "
                        + "total_minor, notes, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(s.guestId(), s.roomId(), s.checkIn(), s.checkOut(), s.nightlyRateMinor(), s.totalMinor(),
                        s.notes(), createdBy)
                .update(keys);
        long id = keys.getKey().longValue();
        jdbc.sql("UPDATE reservations SET reservation_number = CONCAT('R-', LPAD(id, GREATEST(6, LENGTH(id)), '0')) "
                        + "WHERE id = ?")
                .param(id)
                .update();
        return id;
    }

    void update(long id, Stay s) {
        jdbc.sql("UPDATE reservations SET guest_id = ?, room_id = ?, check_in = ?, check_out = ?, "
                        + "nightly_rate_minor = ?, total_minor = ?, notes = ?, version = version + 1 WHERE id = ?")
                .params(s.guestId(), s.roomId(), s.checkIn(), s.checkOut(), s.nightlyRateMinor(), s.totalMinor(),
                        s.notes(), id)
                .update();
    }

    /** Marks a booking just inserted as made online by the guest, waiting for the hotel's approval. */
    void markOnline(long id) {
        jdbc.sql("UPDATE reservations SET source = 'ONLINE', approval = 'PENDING' WHERE id = ?").param(id).update();
    }

    void approve(long id, long userId, Instant at) {
        jdbc.sql("UPDATE reservations SET approval = 'APPROVED', approved_by = ?, approved_at = ?, "
                        + "version = version + 1 WHERE id = ?")
                .params(userId, Timestamp.from(at), id)
                .update();
    }

    void cancel(long id, String reason, long userId, Instant at) {
        jdbc.sql("UPDATE reservations SET status = 'CANCELLED', cancel_reason = ?, cancelled_by = ?, "
                        + "cancelled_at = ?, version = version + 1 WHERE id = ?")
                .params(reason, userId, Timestamp.from(at), id)
                .update();
    }

    /** True if a guest, of any reservation, is physically in the room. Same rule about locking as isTaken. */
    boolean isOccupied(long roomId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM reservations WHERE room_id = ? AND status = 'CHECKED_IN')")
                .param(roomId)
                .query(Boolean.class)
                .single();
    }

    boolean hasOpenPaymentLink(long id) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM payment_links WHERE reservation_id = ? "
                        + "AND status IN ('CREATING', 'PENDING'))")
                .param(id)
                .query(Boolean.class)
                .single();
    }

    void checkIn(long id, long userId, Instant at) {
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN', checked_in_at = ?, checked_in_by = ?, "
                        + "version = version + 1 WHERE id = ?")
                .params(Timestamp.from(at), userId, id)
                .update();
    }

    void extend(long id, LocalDate checkOut, long totalMinor) {
        jdbc.sql("UPDATE reservations SET check_out = ?, total_minor = ?, version = version + 1 WHERE id = ?")
                .params(checkOut, totalMinor, id)
                .update();
    }

    void checkOut(long id, long userId, Instant at, long chargedNights, long finalTotalMinor) {
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_OUT', checked_out_at = ?, checked_out_by = ?, "
                        + "charged_nights = ?, final_total_minor = ?, version = version + 1 WHERE id = ?")
                .params(Timestamp.from(at), userId, chargedNights, finalTotalMinor, id)
                .update();
    }

    private static Reservation.Stayed stayed(ResultSet rs) throws SQLException {
        ZoneId zone = ZoneId.of(rs.getString("time_zone"));
        Instant in = instant(rs, "checked_in_at");
        Instant out = instant(rs, "checked_out_at");
        int nights = rs.getInt("charged_nights");
        Integer chargedNights = rs.wasNull() ? null : nights;
        long total = rs.getLong("final_total_minor");
        Long finalTotal = rs.wasNull() ? null : total;
        return new Reservation.Stayed(in, local(in, zone), rs.getString("checked_in_by_name"), out,
                local(out, zone), rs.getString("checked_out_by_name"), chargedNights, finalTotal);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static String local(Instant instant, ZoneId zone) {
        return instant == null ? null : LOCAL.format(instant.atZone(zone));
    }

    private static Reservation map(ResultSet rs) throws SQLException {
        LocalDate checkIn = rs.getObject("check_in", LocalDate.class);
        LocalDate checkOut = rs.getObject("check_out", LocalDate.class);
        Timestamp cancelledAt = rs.getTimestamp("cancelled_at");
        return new Reservation(rs.getLong("id"), rs.getString("reservation_number"), rs.getLong("guest_id"),
                rs.getString("guest_name"), rs.getString("guest_phone"), rs.getLong("room_id"),
                rs.getString("room_number"), checkIn, checkOut, ChronoUnit.DAYS.between(checkIn, checkOut),
                rs.getLong("nightly_rate_minor"), rs.getLong("total_minor"),
                ReservationStatus.valueOf(rs.getString("status")), rs.getString("notes"),
                rs.getString("cancel_reason"), cancelledAt == null ? null : cancelledAt.toInstant(),
                rs.getString("cancelled_by_name"), rs.getString("created_by_name"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
                rs.getInt("version"), stayed(rs), new Reservation.Money(rs.getLong("charge_minor"),
                        rs.getLong("paid_minor"), rs.getLong("charge_minor") - rs.getLong("paid_minor"),
                        rs.getLong("extras_minor")),
                rs.getString("source"), rs.getString("approval"), rs.getString("approved_by_name"));
    }
}
