package com.guest.auth;

import static com.guest.auth.Permission.*;

import java.util.EnumSet;
import java.util.Set;

public enum Role {
    ADMIN(EnumSet.allOf(Permission.class)),
    RECEPTIONIST(EnumSet.of(VIEW_OPERATIONS, VIEW_GUESTS, MANAGE_GUESTS, MANAGE_RESERVATIONS,
            CHECK_IN_OUT, MARK_ROOM_CLEAN, VIEW_PAYMENTS, RECORD_PAYMENTS)),
    // Read-only, without guest personal details or money.
    VIEWER(EnumSet.of(VIEW_OPERATIONS));

    private final Set<Permission> permissions;

    Role(EnumSet<Permission> permissions) {
        this.permissions = java.util.Collections.unmodifiableSet(permissions);
    }

    public Set<Permission> permissions() { return permissions; }
}
