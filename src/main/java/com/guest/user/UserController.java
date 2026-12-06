package com.guest.user;

import com.guest.audit.AuditLog;
import com.guest.auth.*;
import com.guest.common.Errors;
import com.guest.common.Text;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Users are deactivated, never deleted: the audit trail refers to them. */
@RestController
@RequestMapping("/api/users")
public class UserController {
    public record Create(@NotBlank @Size(min = 3, max = 60) @Pattern(regexp = "[A-Za-z0-9._-]+") String username,
                         @NotBlank @Size(max = 150) String fullName, @NotNull Role role,
                         @NotBlank @Size(max = 200) String password) {}
    public record Update(@NotBlank @Size(max = 150) String fullName, @NotNull Role role, @NotNull Boolean active) {}
    public record PasswordReset(@NotBlank @Size(max = 200) String newPassword) {}

    private final UserRepository users;
    private final SessionService sessions;
    private final BCryptPasswordEncoder encoder;
    private final AuditLog audit;

    public UserController(UserRepository users, SessionService sessions, BCryptPasswordEncoder encoder,
                          AuditLog audit) {
        this.users = users;
        this.sessions = sessions;
        this.encoder = encoder;
        this.audit = audit;
    }

    @Requires(Permission.MANAGE_USERS)
    @GetMapping
    List<UserRepository.Summary> list() {
        return users.findAll();
    }

    @Requires(Permission.MANAGE_USERS)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public UserRepository.Summary create(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser actor,
                                         @Valid @RequestBody Create body) {
        requireStaffRole(body.role());
        PasswordRules.require(body.password());
        long id;
        try {
            id = users.create(body.username(), Text.trim(body.fullName()), encoder.encode(body.password()), body.role());
        } catch (DuplicateKeyException e) {
            throw Errors.conflict("DUPLICATE_USERNAME", "This username is taken");
        }
        audit.record(actor.id(), "USER_CREATED", "USER", id, "role=" + body.role());
        return users.findById(id).orElseThrow(Errors::notFound);
    }

    /** READ_COMMITTED, so the admin check sees what other transactions have just committed. */
    @Requires(Permission.MANAGE_USERS)
    @PutMapping("/{id}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserRepository.Summary update(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser actor,
                                         @PathVariable long id, @Valid @RequestBody Update body) {
        List<Long> admins = users.lockActiveAdminIds();
        var current = users.findById(id).orElseThrow(Errors::notFound);
        requireStaffRole(current.role());
        requireStaffRole(body.role());
        boolean accessChanges = current.role() != body.role() || current.active() != body.active();
        if (id == actor.id() && accessChanges) {
            throw Errors.conflict("CANNOT_CHANGE_OWN_ACCESS", "Another admin must change your role or deactivate you");
        }
        // The actor may have lost admin rights since the request was accepted (two admins, at once).
        if (!admins.contains(actor.id())) throw com.guest.common.ApiException.forbidden();

        users.update(id, Text.trim(body.fullName()), body.role(), body.active());
        if (accessChanges) sessions.endAll(id);
        audit.record(actor.id(), "USER_UPDATED", "USER", id, "role %s -> %s, active %s -> %s"
                .formatted(current.role(), body.role(), current.active(), body.active()));
        return users.findById(id).orElseThrow(Errors::notFound);
    }

    @Requires(Permission.MANAGE_USERS)
    @PostMapping("/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void resetPassword(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser actor, @PathVariable long id,
                              @Valid @RequestBody PasswordReset body) {
        // Your own password is changed with the current one, so a stolen session cannot replace it.
        if (id == actor.id()) {
            throw Errors.conflict("USE_CHANGE_PASSWORD", "Use Change password for your own account");
        }
        requireStaffRole(users.findById(id).orElseThrow(Errors::notFound).role());
        PasswordRules.require(body.newPassword());
        users.updatePassword(id, encoder.encode(body.newPassword()));
        sessions.endAll(id);
        audit.record(actor.id(), "PASSWORD_RESET", "USER", id);
    }

    /** Guests open their own accounts online, tied to their guest profile; staff manage only staff. */
    private static void requireStaffRole(Role role) {
        if (role == Role.GUEST) throw Errors.badRequest("GUEST_ACCOUNT", "Guest accounts are opened by the guests");
    }
}
