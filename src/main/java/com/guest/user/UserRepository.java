package com.guest.user;

import com.guest.auth.Role;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {
    public record Credentials(long id, String username, String fullName, String passwordHash, Role role, boolean active) {}
    public record Summary(long id, String username, String fullName, Role role, boolean active) {}

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Credentials> findByUsername(String username) {
        return jdbc.sql("SELECT id, username, full_name, password_hash, role, active FROM users WHERE username = ?")
                .param(username)
                .query((rs, i) -> new Credentials(rs.getLong("id"), rs.getString("username"),
                        rs.getString("full_name"), rs.getString("password_hash"),
                        Role.valueOf(rs.getString("role")), rs.getBoolean("active")))
                .optional();
    }

    public List<Summary> findAll() {
        return jdbc.sql("SELECT id, username, full_name, role, active FROM users WHERE role <> 'GUEST' ORDER BY username")
                .query((rs, i) -> new Summary(rs.getLong("id"), rs.getString("username"), rs.getString("full_name"),
                        Role.valueOf(rs.getString("role")), rs.getBoolean("active")))
                .list();
    }

    public long count() {
        return jdbc.sql("SELECT COUNT(*) FROM users").query(Long.class).single();
    }

    public long create(String username, String fullName, String passwordHash, Role role) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO users (username, full_name, password_hash, role) VALUES (?, ?, ?, ?)")
                .params(username, fullName, passwordHash, role.name())
                .update(keys);
        return keys.getKey().longValue();
    }

    public void updatePassword(long id, String passwordHash) {
        jdbc.sql("UPDATE users SET password_hash = ? WHERE id = ?").params(passwordHash, id).update();
    }

    public Optional<Summary> findById(long id) {
        return jdbc.sql("SELECT id, username, full_name, role, active FROM users WHERE id = ?")
                .param(id)
                .query((rs, i) -> new Summary(rs.getLong("id"), rs.getString("username"), rs.getString("full_name"),
                        Role.valueOf(rs.getString("role")), rs.getBoolean("active")))
                .optional();
    }

    /** Holds every active admin's row until the transaction ends, and returns their ids. */
    List<Long> lockActiveAdminIds() {
        return jdbc.sql("SELECT id FROM users WHERE role = 'ADMIN' AND active ORDER BY id FOR UPDATE")
                .query(Long.class)
                .list();
    }

    void update(long id, String fullName, Role role, boolean active) {
        jdbc.sql("UPDATE users SET full_name = ?, role = ?, active = ? WHERE id = ?")
                .params(fullName, role.name(), active, id)
                .update();
    }
}
