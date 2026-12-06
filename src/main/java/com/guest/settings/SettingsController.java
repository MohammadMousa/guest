package com.guest.settings;

import com.guest.audit.AuditLog;
import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.auth.SignedIn;
import com.guest.common.Errors;
import com.guest.common.Text;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {
    public record Update(@NotBlank @Size(max = 150) String hotelNameEn, @Size(max = 150) String hotelNameAr,
                         @NotBlank String currencyCode, @NotBlank @Size(max = 60) String timeZone,
                         @NotNull Integer version) {}

    private final SettingsRepository settings;
    private final JdbcClient jdbc;
    private final AuditLog audit;

    public SettingsController(SettingsRepository settings, JdbcClient jdbc, AuditLog audit) {
        this.settings = settings;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /** Hotel name, currency and today's date: every signed-in user needs them, guests included. */
    @SignedIn
    @GetMapping
    HotelSettings get() {
        return settings.get();
    }

    @Requires(Permission.MANAGE_SETTINGS)
    @PutMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HotelSettings update(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
                                @Valid @RequestBody Update body) {
        HotelSettings current = settings.lock();
        if (current.version() != body.version()) throw Errors.stale();

        String code = body.currencyCode().strip().toUpperCase(Locale.ROOT);
        int decimals = decimalsOf(code);
        String zone = body.timeZone().strip();
        if (!ZoneId.getAvailableZoneIds().contains(zone)) {
            throw Errors.badRequest("INVALID_TIME_ZONE", "Unknown time zone");
        }
        // Agreed rates must keep their meaning.
        if (!code.equals(current.currencyCode())
                && jdbc.sql("SELECT COUNT(*) FROM reservations").query(Long.class).single() > 0) {
            throw Errors.conflict("CURRENCY_LOCKED", "The currency cannot change once there are reservations");
        }
        // Prices are stored in the smallest unit: 25000 is 250.00 SAR but 25.000 KWD.
        if (decimals != current.currencyDecimals()
                && jdbc.sql("SELECT COUNT(*) FROM rooms").query(Long.class).single() > 0) {
            throw Errors.conflict("CURRENCY_DECIMALS_LOCKED",
                    "Rooms already have prices, so the new currency must use the same number of decimals");
        }
        settings.update(Text.trim(body.hotelNameEn()), Text.optional(body.hotelNameAr()), code, zone);
        audit.record(user.id(), "SETTINGS_UPDATED", "SETTINGS", 1L,
                "currency %s -> %s, time zone %s -> %s".formatted(current.currencyCode(), code, current.timeZone(), zone));
        return settings.get();
    }

    private static int decimalsOf(String code) {
        try {
            int decimals = Currency.getInstance(code).getDefaultFractionDigits();
            if (decimals >= 0) return decimals;
        } catch (IllegalArgumentException ignored) {
            // Reported below.
        }
        throw Errors.badRequest("INVALID_CURRENCY", "Unknown currency");
    }
}
