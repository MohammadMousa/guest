package com.guest.auth;

import com.guest.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Opaque bearer tokens. Only their SHA-256 hash is stored. */
@Service
public class SessionService {
    private final JdbcClient jdbc;
    private final SessionProperties properties;
    private final SecureRandom random = new SecureRandom();

    public SessionService(JdbcClient jdbc, SessionProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    public String create(long userId) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        Instant now = Instant.now();
        jdbc.sql("DELETE FROM user_sessions WHERE user_id = ? AND (expires_at <= ? OR last_seen_at <= ?)")
                .params(userId, Timestamp.from(now), Timestamp.from(now.minus(properties.idleTimeout())))
                .update();
        jdbc.sql("INSERT INTO user_sessions (token_hash, user_id, created_at, last_seen_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?)")
                .params(hash(token), userId, Timestamp.from(now), Timestamp.from(now),
                        Timestamp.from(now.plus(properties.maxLifetime())))
                .update();
        return token;
    }

    /** The user behind an Authorization header. Role and active flag are read on every request. */
    public CurrentUser require(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw ApiException.unauthorized();
        }
        String tokenHash = hash(authorization.substring(7).trim());
        Instant now = Instant.now();
        CurrentUser user = jdbc.sql("SELECT u.id, u.username, u.full_name, u.role FROM user_sessions s "
                        + "JOIN users u ON u.id = s.user_id "
                        + "WHERE s.token_hash = ? AND u.active AND s.expires_at > ? AND s.last_seen_at > ?")
                .params(tokenHash, Timestamp.from(now), Timestamp.from(now.minus(properties.idleTimeout())))
                .query((rs, i) -> new CurrentUser(rs.getLong("id"), rs.getString("username"),
                        rs.getString("full_name"), Role.valueOf(rs.getString("role")), tokenHash))
                .optional()
                .orElseThrow(ApiException::unauthorized);
        // At most one write per minute per session.
        jdbc.sql("UPDATE user_sessions SET last_seen_at = ? WHERE token_hash = ? AND last_seen_at < ?")
                .params(Timestamp.from(now), tokenHash, Timestamp.from(now.minusSeconds(60)))
                .update();
        return user;
    }

    public void end(String tokenHash) {
        jdbc.sql("DELETE FROM user_sessions WHERE token_hash = ?").param(tokenHash).update();
    }

    public void endOthers(long userId, String keepTokenHash) {
        jdbc.sql("DELETE FROM user_sessions WHERE user_id = ? AND token_hash <> ?")
                .params(userId, keepTokenHash)
                .update();
    }

    public void endAll(long userId) {
        jdbc.sql("DELETE FROM user_sessions WHERE user_id = ?").param(userId).update();
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
