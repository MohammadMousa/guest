package com.guest.guest;

import com.guest.audit.AuditLog;
import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import com.guest.common.Errors;
import com.guest.common.Text;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Guest profiles. There is no delete: past reservations must keep their guest. */
@RestController
@RequestMapping("/api/guests")
public class GuestController {
    /** The list leaves out identification and notes; only a single profile returns them. */
    public record GuestSummary(long id, String fullName, String phone, String email, String nationality) {}

    public record Guest(long id, String fullName, String phone, String email, String nationality,
                        IdentificationType identificationType, String identificationNumber, String notes,
                        int version) {}

    public record GuestPage(List<GuestSummary> items, long total, int page, int size) {}

    /** {@code version} is required when editing and ignored when creating. */
    public record GuestRequest(@NotBlank @Size(max = 150) String fullName, @NotBlank @Size(max = 30) String phone,
                               @Email @Size(max = 200) String email, @Pattern(regexp = "[A-Za-z]{2}") String nationality,
                               IdentificationType identificationType, @Size(max = 50) String identificationNumber,
                               @Size(max = 1000) String notes, Integer version) {
        public GuestRequest {
            fullName = Text.trim(fullName);
            phone = Text.trim(phone);
            email = Text.optional(email);
            nationality = Text.optional(nationality);
            identificationNumber = Text.optional(identificationNumber);
            notes = Text.optional(notes);
        }
    }

    private final JdbcClient jdbc;
    private final AuditLog audit;

    public GuestController(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Requires(Permission.VIEW_GUESTS)
    @GetMapping
    GuestPage search(@RequestParam(name = "q", defaultValue = "") String query,
                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        int pageSize = Math.clamp(size, 1, 100);
        int pageNumber = Math.clamp(page, 0, 100_000);
        String term = query.strip();
        String where = "";
        var params = new ArrayList<Object>();
        if (!term.isEmpty()) {
            where = " WHERE full_name LIKE ?";
            params.add(Text.likeContains(term));
            String digits = Text.digits(term);
            // Only a term that looks like a phone number searches phones.
            if (!digits.isEmpty() && term.codePoints().allMatch(c -> Character.isDigit(c) || " +-()".indexOf(c) >= 0)) {
                where += " OR phone_digits LIKE ?";
                params.add(Text.likeContains(digits));
            }
        }
        long total = jdbc.sql("SELECT COUNT(*) FROM guests" + where).params(params).query(Long.class).single();
        params.add(pageSize);
        params.add((long) pageNumber * pageSize);
        var items = jdbc.sql("SELECT id, full_name, phone, email, nationality FROM guests" + where
                        + " ORDER BY full_name, id LIMIT ? OFFSET ?")
                .params(params)
                .query((rs, i) -> new GuestSummary(rs.getLong("id"), rs.getString("full_name"), rs.getString("phone"),
                        rs.getString("email"), rs.getString("nationality")))
                .list();
        return new GuestPage(items, total, pageNumber, pageSize);
    }

    @Requires(Permission.VIEW_GUESTS)
    @GetMapping("/{id}")
    Guest get(@PathVariable long id) {
        return find(id);
    }

    @Requires(Permission.MANAGE_GUESTS)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Guest create(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
                        @Valid @RequestBody GuestRequest body) {
        String digits = requirePhone(body.phone());
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO guests (full_name, phone, phone_digits, email, nationality, identification_type, "
                        + "identification_number, notes, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(body.fullName(), body.phone(), digits, body.email(), country(body), idType(body),
                        body.identificationNumber(), body.notes(), user.id())
                .update(keys);
        long id = keys.getKey().longValue();
        audit.record(user.id(), "GUEST_CREATED", "GUEST", id);
        return find(id);
    }

    @Requires(Permission.MANAGE_GUESTS)
    @PutMapping("/{id}")
    @Transactional
    public Guest update(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable long id,
                        @Valid @RequestBody GuestRequest body) {
        find(id);
        String digits = requirePhone(body.phone());
        if (body.version() == null) throw Errors.stale();
        int changed = jdbc.sql("UPDATE guests SET full_name = ?, phone = ?, phone_digits = ?, email = ?, "
                        + "nationality = ?, identification_type = ?, identification_number = ?, notes = ?, "
                        + "version = version + 1 WHERE id = ? AND version = ?")
                .params(body.fullName(), body.phone(), digits, body.email(), country(body), idType(body),
                        body.identificationNumber(), body.notes(), id, body.version())
                .update();
        if (changed == 0) throw Errors.stale();
        audit.record(user.id(), "GUEST_UPDATED", "GUEST", id);
        return find(id);
    }

    private static String requirePhone(String phone) {
        String digits = Text.digits(phone);
        if (digits.length() < 5) throw Errors.badRequest("INVALID_PHONE", "Enter a valid phone number");
        return digits;
    }

    private static String country(GuestRequest body) {
        if (body.nationality() == null) return null;
        String code = body.nationality().toUpperCase(Locale.ROOT);
        if (!List.of(Locale.getISOCountries()).contains(code)) {
            throw Errors.badRequest("INVALID_NATIONALITY", "Unknown country code");
        }
        return code;
    }

    private static String idType(GuestRequest body) {
        return body.identificationType() == null ? null : body.identificationType().name();
    }

    private Guest find(long id) {
        return jdbc.sql("SELECT id, full_name, phone, email, nationality, identification_type, "
                        + "identification_number, notes, version FROM guests WHERE id = ?")
                .param(id)
                .query((rs, i) -> map(rs))
                .optional()
                .orElseThrow(Errors::notFound);
    }

    private static Guest map(ResultSet rs) throws SQLException {
        String type = rs.getString("identification_type");
        return new Guest(rs.getLong("id"), rs.getString("full_name"), rs.getString("phone"), rs.getString("email"),
                rs.getString("nationality"), type == null ? null : IdentificationType.valueOf(type),
                rs.getString("identification_number"), rs.getString("notes"), rs.getInt("version"));
    }
}
