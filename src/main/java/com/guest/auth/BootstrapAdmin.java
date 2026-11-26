package com.guest.auth;

import com.guest.audit.AuditLog;
import com.guest.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Creates the first admin from the environment, only while there are no users. There is no default password. */
@Component
public class BootstrapAdmin implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BootstrapAdmin.class);

    private final UserRepository users;
    private final BCryptPasswordEncoder encoder;
    private final AuditLog audit;
    private final String username;
    private final String password;

    public BootstrapAdmin(UserRepository users, BCryptPasswordEncoder encoder, AuditLog audit,
                          @Value("${guest.bootstrap-admin.username}") String username,
                          @Value("${guest.bootstrap-admin.password}") String password) {
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
        this.username = username.trim();
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (users.count() > 0) return;
        if (username.isEmpty() || !PasswordRules.isAcceptable(password)) {
            log.warn("No users yet. Set ADMIN_USERNAME and ADMIN_PASSWORD (8+ characters) and restart.");
            return;
        }
        long id = users.create(username, "Administrator", encoder.encode(password), Role.ADMIN);
        audit.record(null, "FIRST_ADMIN_CREATED", "USER", id);
        log.info("Created the first admin account");
    }
}
