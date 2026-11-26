package com.guest.auth;

import com.guest.audit.AuditLog;
import com.guest.common.ApiException;
import com.guest.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public record LoginRequest(@NotBlank @Size(max = 60) String username, @NotBlank @Size(max = 200) String password) {}
    public record PasswordChange(@NotBlank @Size(max = 200) String currentPassword,
                                 @NotBlank @Size(max = 200) String newPassword) {}
    public record Profile(long id, String username, String fullName, Role role, Set<Permission> permissions) {
        static Profile of(long id, String username, String fullName, Role role) {
            return new Profile(id, username, fullName, role, role.permissions());
        }
    }
    public record LoginResponse(String token, Profile user) {}

    private final UserRepository users;
    private final SessionService sessions;
    private final LoginThrottle throttle;
    private final BCryptPasswordEncoder encoder;
    private final AuditLog audit;
    /** Checked when the username is unknown, so both failures take about as long. */
    private final String dummyHash;

    public AuthController(UserRepository users, SessionService sessions, LoginThrottle throttle,
                          BCryptPasswordEncoder encoder, AuditLog audit) {
        this.users = users;
        this.sessions = sessions;
        this.throttle = throttle;
        this.encoder = encoder;
        this.audit = audit;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    @PublicEndpoint
    @PostMapping("/login")
    LoginResponse login(@Valid @RequestBody LoginRequest body, HttpServletRequest request) {
        String username = body.username().trim();
        String ip = request.getRemoteAddr();
        throttle.begin(username, ip);

        var user = users.findByUsername(username);
        boolean matches = PasswordRules.fitsBcrypt(body.password())
                && encoder.matches(body.password(), user.map(UserRepository.Credentials::passwordHash).orElse(dummyHash));
        if (!matches || user.isEmpty() || !user.get().active()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Wrong username or password");
        }
        throttle.succeeded(username, ip);
        var found = user.get();
        return new LoginResponse(sessions.create(found.id()),
                Profile.of(found.id(), found.username(), found.fullName(), found.role()));
    }

    @SignedIn
    @GetMapping("/me")
    Profile me(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user) {
        return Profile.of(user.id(), user.username(), user.fullName(), user.role());
    }

    @SignedIn
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user) {
        sessions.end(user.tokenHash());
    }

    @SignedIn
    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void changePassword(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
                               @Valid @RequestBody PasswordChange body, HttpServletRequest request) {
        // A stolen session must not allow unlimited guessing of the current password.
        throttle.begin(user.username(), request.getRemoteAddr());
        var credentials = users.findByUsername(user.username()).orElseThrow(ApiException::unauthorized);
        if (!PasswordRules.fitsBcrypt(body.currentPassword())
                || !encoder.matches(body.currentPassword(), credentials.passwordHash())) {
            // Not 401: the session is fine, so the dashboard must not sign the user out.
            throw new ApiException(HttpStatus.BAD_REQUEST, "WRONG_CURRENT_PASSWORD", "Current password is wrong");
        }
        throttle.succeeded(user.username(), request.getRemoteAddr());
        PasswordRules.require(body.newPassword());
        users.updatePassword(user.id(), encoder.encode(body.newPassword()));
        sessions.endOthers(user.id(), user.tokenHash());
        audit.record(user.id(), "PASSWORD_CHANGED", "USER", user.id());
    }
}
