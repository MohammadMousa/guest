package com.guest.auth;

public record CurrentUser(long id, String username, String fullName, Role role, String tokenHash) {
    public static final String ATTRIBUTE = "guest.currentUser";
}
