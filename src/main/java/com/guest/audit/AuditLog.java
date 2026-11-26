package com.guest.audit;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Who did what. Call inside the same transaction as the change it records. */
@Component
public class AuditLog {
    private final JdbcClient jdbc;

    public AuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Long actorUserId, String action, String entityType, Long entityId) {
        record(actorUserId, action, entityType, entityId, null);
    }

    /** {@code details} must never hold guests' personal data or passwords. */
    public void record(Long actorUserId, String action, String entityType, Long entityId, String details) {
        String trimmed = details != null && details.length() > 500 ? details.substring(0, 500) : details;
        jdbc.sql("INSERT INTO audit_log (actor_user_id, action, entity_type, entity_id, details) VALUES (?, ?, ?, ?, ?)")
                .params(actorUserId, action, entityType, entityId, trimmed)
                .update();
    }
}
