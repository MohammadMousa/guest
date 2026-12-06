package com.guest.auth;

import static com.guest.auth.Permission.*;

import java.util.EnumSet;
import java.util.Set;

public enum Role {
    // Shown as "Manager" in the dashboard.
    ADMIN(EnumSet.complementOf(EnumSet.of(BOOK_ONLINE))),
    RECEPTIONIST(EnumSet.of(VIEW_OPERATIONS, VIEW_GUESTS, MANAGE_GUESTS, MANAGE_RESERVATIONS,
            CHECK_IN_OUT, MARK_ROOM_CLEAN, VIEW_PAYMENTS, RECORD_PAYMENTS, ADD_CHARGES)),
    // Any member of staff who enters extras on a guest's bill: restaurant, laundry, spa and so on.
    EMPLOYEE(EnumSet.of(ADD_CHARGES)),
    // Read-only, without guest personal details or money.
    VIEWER(EnumSet.of(VIEW_OPERATIONS)),
    // A hotel guest who signed up online. Sees only their own bookings.
    GUEST(EnumSet.of(BOOK_ONLINE));

    private final Set<Permission> permissions;

    Role(EnumSet<Permission> permissions) {
        this.permissions = java.util.Collections.unmodifiableSet(permissions);
    }

    public Set<Permission> permissions() { return permissions; }
}
