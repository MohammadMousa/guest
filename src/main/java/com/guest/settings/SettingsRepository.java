package com.guest.settings;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SettingsRepository {
    private static final String SELECT =
            "SELECT hotel_name_en, hotel_name_ar, currency_code, time_zone, version FROM hotel_settings WHERE id = 1";

    private final JdbcClient jdbc;

    private final Clock clock;

    public SettingsRepository(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public HotelSettings get() {
        return jdbc.sql(SELECT).query((rs, i) -> map(rs)).single();
    }

    /**
     * Like {@link #lock}, but bookings may hold it together. It only keeps the settings from being changed.
     */
    public HotelSettings lockShared() {
        return jdbc.sql(SELECT + " FOR SHARE").query((rs, i) -> map(rs)).single();
    }

    /**
     * Reads the settings and holds their row until the transaction ends. Anything that saves a price
     * takes this lock, so the currency cannot change underneath it.
     */
    public HotelSettings lock() {
        return jdbc.sql(SELECT + " FOR UPDATE").query((rs, i) -> map(rs)).single();
    }

    void update(String nameEn, String nameAr, String currencyCode, String timeZone) {
        jdbc.sql("UPDATE hotel_settings SET hotel_name_en = ?, hotel_name_ar = ?, currency_code = ?, "
                        + "time_zone = ?, version = version + 1 WHERE id = 1")
                .params(nameEn, nameAr, currencyCode, timeZone)
                .update();
    }

    private HotelSettings map(ResultSet rs) throws SQLException {
        String code = rs.getString("currency_code");
        return new HotelSettings(rs.getString("hotel_name_en"), rs.getString("hotel_name_ar"), code,
                Currency.getInstance(code).getDefaultFractionDigits(), rs.getString("time_zone"),
                rs.getInt("version"), LocalDate.now(clock.withZone(ZoneId.of(rs.getString("time_zone")))));
    }
}
