package com.guest.auth;

import com.guest.common.ApiException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;

public final class PasswordRules {
    private PasswordRules() {}

    /** BCrypt reads at most 72 bytes; Arabic letters take two bytes each. */
    public static boolean isAcceptable(String password) {
        return password.length() >= 8 && fitsBcrypt(password);
    }

    public static boolean fitsBcrypt(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    public static void require(String password) {
        if (!isAcceptable(password)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD",
                    "Use at least 8 characters and no more than 72 bytes");
        }
    }
}
