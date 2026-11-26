package com.guest.common;

import org.springframework.http.HttpStatus;

public final class Errors {
    private Errors() {}

    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found");
    }

    /** Someone else saved this record after the caller loaded it. */
    public static ApiException stale() {
        return conflict("STALE_DATA", "This was changed by someone else. Reload and try again");
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
