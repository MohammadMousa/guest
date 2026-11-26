package com.guest.room;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class RoomRepository {
    public record Room(long id, String roomNumber, long roomTypeId, String roomTypeNameEn, String roomTypeNameAr,
                       int capacity, long defaultPriceMinor, RoomStatus status, String description,
                       boolean active, int version) {}

    public record Details(String roomNumber, long roomTypeId, int capacity, long defaultPriceMinor,
                          String description) {}

    private static final String SELECT = "SELECT r.id, r.room_number, r.room_type_id, t.name_en, t.name_ar, "
            + "r.capacity, r.default_price_minor, r.status, r.description, r.active, r.version "
            + "FROM rooms r JOIN room_types t ON t.id = r.room_type_id";

    private final JdbcClient jdbc;

    public RoomRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Room> find(Long roomTypeId, RoomStatus status, boolean includeInactive) {
        var conditions = new ArrayList<String>();
        var params = new ArrayList<Object>();
        if (!includeInactive) conditions.add("r.active");
        if (roomTypeId != null) {
            conditions.add("r.room_type_id = ?");
            params.add(roomTypeId);
        }
        if (status != null) {
            conditions.add("r.status = ?");
            params.add(status.name());
        }
        String where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        // Shorter numbers first, so 2 comes before 10.
        return jdbc.sql(SELECT + where + " ORDER BY CHAR_LENGTH(r.room_number), r.room_number")
                .params(params)
                .query((rs, i) -> map(rs))
                .list();
    }

    public Optional<Room> findById(long id) {
        return jdbc.sql(SELECT + " WHERE r.id = ?").param(id).query((rs, i) -> map(rs)).optional();
    }

    /** Holds the room's row until the transaction ends. */
    public Optional<Room> lockById(long id) {
        return jdbc.sql(SELECT + " WHERE r.id = ? FOR UPDATE OF r").param(id).query((rs, i) -> map(rs)).optional();
    }

    long create(Details d) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO rooms (room_number, room_type_id, capacity, default_price_minor, description) "
                        + "VALUES (?, ?, ?, ?, ?)")
                .params(d.roomNumber(), d.roomTypeId(), d.capacity(), d.defaultPriceMinor(), d.description())
                .update(keys);
        return keys.getKey().longValue();
    }

    void update(long id, Details d, boolean active) {
        jdbc.sql("UPDATE rooms SET room_number = ?, room_type_id = ?, capacity = ?, default_price_minor = ?, "
                        + "description = ?, active = ?, version = version + 1 WHERE id = ?")
                .params(d.roomNumber(), d.roomTypeId(), d.capacity(), d.defaultPriceMinor(), d.description(), active, id)
                .update();
    }

    void updateStatus(long id, RoomStatus status) {
        jdbc.sql("UPDATE rooms SET status = ?, version = version + 1 WHERE id = ?")
                .params(status.name(), id)
                .update();
    }

    /** For check-out, inside its transaction and after {@link #lockById}. */
    public void markDirty(long id) {
        updateStatus(id, RoomStatus.DIRTY);
    }

    private static Room map(ResultSet rs) throws SQLException {
        return new Room(rs.getLong("id"), rs.getString("room_number"), rs.getLong("room_type_id"),
                rs.getString("name_en"), rs.getString("name_ar"), rs.getInt("capacity"),
                rs.getLong("default_price_minor"), RoomStatus.valueOf(rs.getString("status")),
                rs.getString("description"), rs.getBoolean("active"), rs.getInt("version"));
    }
}
