package com.guest.charge;

import com.guest.audit.AuditLog;
import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.common.Errors;
import com.guest.common.Text;
import com.guest.reservation.ReservationLedger;
import com.guest.settings.HotelSettings;
import com.guest.settings.SettingsRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * Additions to a guest's bill: room service, restaurant, laundry and the like. Any member of staff with
 * ADD_CHARGES enters them, but only while the guest is checked in. A charge is never edited or deleted:
 * a mistake is voided, with a reason, by an admin, and only before the guest checks out.
 */
@RestController
public class ChargeController {
    private static final long MAX_PRICE_MINOR = 100_000_000_000L;

    public record ChargeRequest(@NotNull ChargeCategory category, @NotBlank @Size(max = 200) String description,
                                @NotNull @Min(1) @Max(999) Integer quantity,
                                @NotNull @Min(1) @Max(MAX_PRICE_MINOR) Long unitPriceMinor,
                                @NotBlank String currencyCode, @Size(max = 64) String requestKey) {}

    public record VoidRequest(@NotBlank @Size(max = 500) String reason) {}

    public record Charge(long id, long reservationId, String reservationNumber, String roomNumber, String guestName,
                         ChargeCategory category, String description, int quantity, long unitPriceMinor,
                         long amountMinor, LocalDate chargeDate, String recordedBy, Instant recordedAt,
                         boolean voided, String voidReason, String voidedBy) {}

    /** A guest staying now, as staff entering a charge need to find them: by room. */
    public record InHouse(long reservationId, String reservationNumber, String roomNumber, String roomTypeNameEn,
                          String roomTypeNameAr, String guestName, LocalDate checkIn, LocalDate checkOut,
                          long extrasMinor, long chargesCount) {}

    private static final String SELECT = "SELECT c.*, r.reservation_number, m.room_number, g.full_name AS guest_name, "
            + "ru.full_name AS recorded_by_name, vu.full_name AS voided_by_name FROM charges c "
            + "JOIN reservations r ON r.id = c.reservation_id JOIN rooms m ON m.id = r.room_id "
            + "JOIN guests g ON g.id = r.guest_id JOIN users ru ON ru.id = c.recorded_by "
            + "LEFT JOIN users vu ON vu.id = c.voided_by ";

    private final JdbcClient jdbc;
    private final ReservationLedger ledger;
    private final SettingsRepository settings;
    private final AuditLog audit;
    private final Clock clock;

    ChargeController(JdbcClient jdbc, ReservationLedger ledger, SettingsRepository settings, AuditLog audit,
                     Clock clock) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
    }

    /** Guests staying now, by room number. */
    @Requires(Permission.ADD_CHARGES)
    @GetMapping("/api/in-house")
    List<InHouse> inHouse() {
        return jdbc.sql("SELECT r.id, r.reservation_number, m.room_number, t.name_en, t.name_ar, g.full_name, "
                        + "r.check_in, r.check_out, " + ReservationLedger.EXTRAS + " AS extras, "
                        + "(SELECT COUNT(*) FROM charges c WHERE c.reservation_id = r.id AND c.voided_at IS NULL) "
                        + "FROM reservations r JOIN rooms m ON m.id = r.room_id "
                        + "JOIN room_types t ON t.id = m.room_type_id JOIN guests g ON g.id = r.guest_id "
                        + "WHERE r.status = 'CHECKED_IN' ORDER BY CHAR_LENGTH(m.room_number), m.room_number")
                .query((rs, i) -> new InHouse(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class),
                        rs.getObject(8, LocalDate.class), rs.getLong(9), rs.getLong(10)))
                .list();
    }

    /** One reservation's charges, or the latest ones across the hotel for a date range. */
    @Requires(Permission.ADD_CHARGES)
    @GetMapping("/api/charges")
    List<Charge> list(@RequestParam(required = false) Long reservationId,
                      @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        if (reservationId != null) {
            return jdbc.sql(SELECT + "WHERE c.reservation_id = ? ORDER BY c.id DESC").param(reservationId)
                    .query((rs, i) -> map(rs)).list();
        }
        LocalDate today = settings.get().today();
        return jdbc.sql(SELECT + "WHERE c.charge_date BETWEEN ? AND ? ORDER BY c.id DESC LIMIT 200")
                .params(from == null ? today : from, to == null ? today : to)
                .query((rs, i) -> map(rs))
                .list();
    }

    @Requires(Permission.ADD_CHARGES)
    @PostMapping("/api/reservations/{id}/charges")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Charge add(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                      @Valid @RequestBody ChargeRequest body) {
        HotelSettings hotel = settings.lockShared();
        ledger.lock(id).orElseThrow(Errors::notFound);
        String key = Text.optional(body.requestKey());
        if (key != null) {
            var repeat = jdbc.sql(SELECT + "WHERE c.request_key = ?").param(key).query((rs, i) -> map(rs)).optional();
            if (repeat.isPresent()) {
                if (repeat.get().reservationId() != id) {
                    throw Errors.conflict("REQUEST_KEY_REUSED", "This request was already used for another charge");
                }
                return repeat.get();
            }
        }
        if (!hotel.currencyCode().equals(body.currencyCode())) {
            throw Errors.conflict("CURRENCY_CHANGED", "The hotel's currency has changed. Reload and try again");
        }
        requireCheckedIn(id);
        long amount = Math.multiplyExact(body.quantity().longValue(), body.unitPriceMinor());
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO charges (reservation_id, category, description, quantity, unit_price_minor, "
                        + "amount_minor, charge_date, request_key, recorded_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, body.category().name(), Text.trim(body.description()), body.quantity(),
                        body.unitPriceMinor(), amount, hotel.today(), key, user.id())
                .update(keys);
        long chargeId = keys.getKey().longValue();
        audit.record(user.id(), "CHARGE_ADDED", "CHARGE", chargeId,
                "reservation %d, %s, %d".formatted(id, body.category(), amount));
        return find(chargeId);
    }

    @Requires(Permission.VOID_CHARGES)
    @PostMapping("/api/charges/{id}/void")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Charge voidCharge(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                             @Valid @RequestBody VoidRequest body) {
        Charge before = find(id);
        ledger.lock(before.reservationId()).orElseThrow(Errors::notFound);
        Charge current = find(id);
        if (current.voided()) throw Errors.conflict("ALREADY_VOIDED", "This charge is already voided");
        // Once the guest has left, the bill is closed: refund instead.
        requireCheckedIn(current.reservationId());
        jdbc.sql("UPDATE charges SET voided_at = ?, voided_by = ?, void_reason = ? WHERE id = ? AND voided_at IS NULL")
                .params(Timestamp.from(clock.instant()), user.id(), Text.trim(body.reason()), id)
                .update();
        audit.record(user.id(), "CHARGE_VOIDED", "CHARGE", id, "reservation " + current.reservationId());
        return find(id);
    }

    private void requireCheckedIn(long reservationId) {
        String status = jdbc.sql("SELECT status FROM reservations WHERE id = ?").param(reservationId)
                .query(String.class).single();
        if (!status.equals("CHECKED_IN")) {
            throw Errors.conflict("NOT_IN_HOUSE", "Charges can be added or voided only while the guest is staying");
        }
    }

    private Charge find(long id) {
        return jdbc.sql(SELECT + "WHERE c.id = ?").param(id).query((rs, i) -> map(rs)).optional()
                .orElseThrow(Errors::notFound);
    }

    private static Charge map(ResultSet rs) throws SQLException {
        Timestamp voidedAt = rs.getTimestamp("voided_at");
        return new Charge(rs.getLong("id"), rs.getLong("reservation_id"), rs.getString("reservation_number"),
                rs.getString("room_number"), rs.getString("guest_name"),
                ChargeCategory.valueOf(rs.getString("category")), rs.getString("description"),
                rs.getInt("quantity"), rs.getLong("unit_price_minor"), rs.getLong("amount_minor"),
                rs.getObject("charge_date", LocalDate.class), rs.getString("recorded_by_name"),
                rs.getTimestamp("recorded_at").toInstant(), voidedAt != null, rs.getString("void_reason"),
                rs.getString("voided_by_name"));
    }
}
