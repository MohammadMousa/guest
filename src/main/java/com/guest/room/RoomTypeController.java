package com.guest.room;

import com.guest.audit.AuditLog;
import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.common.Errors;
import com.guest.common.Text;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/room-types")
public class RoomTypeController {
    public record RoomType(long id, String nameEn, String nameAr, boolean active, int version) {}
    public record Create(@NotBlank @Size(max = 80) String nameEn, @Size(max = 80) String nameAr) {}
    public record Update(@NotBlank @Size(max = 80) String nameEn, @Size(max = 80) String nameAr,
                         @NotNull Boolean active, @NotNull Integer version) {}

    private static final String SELECT = "SELECT id, name_en, name_ar, active, version FROM room_types";

    private final JdbcClient jdbc;
    private final AuditLog audit;

    public RoomTypeController(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Requires(Permission.VIEW_OPERATIONS)
    @GetMapping
    List<RoomType> list() {
        return jdbc.sql(SELECT + " ORDER BY name_en").query((rs, i) -> map(rs)).list();
    }

    @Requires(Permission.MANAGE_ROOMS)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public RoomType create(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @Valid @RequestBody Create body) {
        var keys = new GeneratedKeyHolder();
        try {
            jdbc.sql("INSERT INTO room_types (name_en, name_ar) VALUES (?, ?)")
                    .params(Text.trim(body.nameEn()), Text.optional(body.nameAr()))
                    .update(keys);
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
        long id = keys.getKey().longValue();
        audit.record(user.id(), "ROOM_TYPE_CREATED", "ROOM_TYPE", id, Text.trim(body.nameEn()));
        return find(id);
    }

    @Requires(Permission.MANAGE_ROOMS)
    @PutMapping("/{id}")
    @Transactional
    public RoomType update(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                           @Valid @RequestBody Update body) {
        find(id);
        try {
            int changed = jdbc.sql("UPDATE room_types SET name_en = ?, name_ar = ?, active = ?, "
                            + "version = version + 1 WHERE id = ? AND version = ?")
                    .params(Text.trim(body.nameEn()), Text.optional(body.nameAr()), body.active(), id, body.version())
                    .update();
            if (changed == 0) throw Errors.stale();
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
        audit.record(user.id(), "ROOM_TYPE_UPDATED", "ROOM_TYPE", id,
                "%s, active=%s".formatted(Text.trim(body.nameEn()), body.active()));
        return find(id);
    }

    private RoomType find(long id) {
        return jdbc.sql(SELECT + " WHERE id = ?").param(id).query((rs, i) -> map(rs)).optional()
                .orElseThrow(Errors::notFound);
    }

    private static RuntimeException duplicate() {
        return Errors.conflict("DUPLICATE_ROOM_TYPE", "A room type with this name already exists");
    }

    private static RoomType map(ResultSet rs) throws SQLException {
        return new RoomType(rs.getLong("id"), rs.getString("name_en"), rs.getString("name_ar"),
                rs.getBoolean("active"), rs.getInt("version"));
    }
}
