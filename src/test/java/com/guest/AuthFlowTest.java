package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.Role;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Import(AuthFlowTest.ForgottenAnnotation.class)
class AuthFlowTest extends IntegrationTest {

    @TestConfiguration
    @RestController
    static class ForgottenAnnotation {
        @GetMapping("/api/test/unannotated")
        String unannotated() { return "should never be returned"; }
    }

    @Test
    void adminSignsInAndReadsProfile() throws Exception {
        String token = token("admin", "admin-test-password");
        var me = get("/api/auth/me", token);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.raw()).contains("\"role\":\"ADMIN\"", "MANAGE_USERS").doesNotContain("password");
        assertThat(get("/api/users", token).status()).isEqualTo(200);
    }

    @Test
    void onlyTheTokenHashIsStored() throws Exception {
        String token = token("admin", "admin-test-password");
        assertThat(jdbc.sql("SELECT token_hash FROM user_sessions").query(String.class).single())
                .hasSize(64).isNotEqualTo(token);
    }

    @Test
    void otherRolesCannotManageUsers() throws Exception {
        for (Role role : new Role[] {Role.RECEPTIONIST, Role.VIEWER}) {
            String name = role.name().toLowerCase();
            var response = get("/api/users", staff(name, role));
            assertThat(response.status()).isEqualTo(403);
            assertThat(response.raw()).contains("FORBIDDEN");
        }
    }

    @Test
    void missingOrUnknownTokenIsRefused() throws Exception {
        assertThat(get("/api/users", null).status()).isEqualTo(401);
        assertThat(get("/api/users", "not-a-token").status()).isEqualTo(401);
    }

    @Test
    void endpointWithoutAccessAnnotationIsDeniedEvenToAdmin() throws Exception {
        assertThat(get("/api/test/unannotated", token("admin", "admin-test-password")).status()).isEqualTo(403);
    }

    @Test
    void thereIsNoPublicRegistration() throws Exception {
        assertThat(post("/api/auth/register", "{}", null).status()).isEqualTo(404);
        assertThat(post("/api/auth/guest", "{}", null).status()).isEqualTo(404);
    }

    @Test
    void wrongPasswordAndUnknownUserLookTheSame() throws Exception {
        var wrong = login("admin", "wrong-password");
        var unknown = login("nobody", "wrong-password");
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(unknown.raw()).isEqualTo(wrong.raw());
    }

    @Test
    void repeatedFailuresLockTheUsernameEvenWithAFakedAddress() throws Exception {
        for (int i = 0; i < 5; i++) assertThat(login("admin", "wrong-password").status()).isEqualTo(401);
        var request = request("/api/auth/login", null)
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", "203.0.113.9")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"username\":\"ADMIN\",\"password\":\"admin-test-password\"}"));
        var locked = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(locked.statusCode()).isEqualTo(429);
        assertThat(locked.headers().firstValue("Retry-After")).isPresent();
    }

    @Test
    void signOutEndsTheSession() throws Exception {
        String token = token("admin", "admin-test-password");
        assertThat(post("/api/auth/logout", "", token).status()).isEqualTo(204);
        assertThat(get("/api/auth/me", token).status()).isEqualTo(401);
    }

    @Test
    void expiredAndIdleSessionsAreRefused() throws Exception {
        String expired = token("admin", "admin-test-password");
        jdbc.sql("UPDATE user_sessions SET expires_at = '2000-01-01'").update();
        assertThat(get("/api/auth/me", expired).status()).isEqualTo(401);

        String idle = token("admin", "admin-test-password");
        jdbc.sql("UPDATE user_sessions SET last_seen_at = '2000-01-01'").update();
        assertThat(get("/api/auth/me", idle).status()).isEqualTo(401);
    }

    @Test
    void deactivatedUserLosesAccessAtOnce() throws Exception {
        String token = token("admin", "admin-test-password");
        jdbc.sql("UPDATE users SET active = FALSE").update();
        assertThat(get("/api/auth/me", token).status()).isEqualTo(401);
        assertThat(login("admin", "admin-test-password").status()).isEqualTo(401);
    }

    @Test
    void passwordChangeSignsOutOtherSessions() throws Exception {
        String mine = token("admin", "admin-test-password");
        String other = token("admin", "admin-test-password");
        var changed = post("/api/auth/password",
                "{\"currentPassword\":\"admin-test-password\",\"newPassword\":\"a-new-password\"}", mine);
        assertThat(changed.status()).isEqualTo(204);
        assertThat(get("/api/auth/me", mine).status()).isEqualTo(200);
        assertThat(get("/api/auth/me", other).status()).isEqualTo(401);
        assertThat(login("admin", "a-new-password").status()).isEqualTo(200);
    }

    @Test
    void errorsHaveACodeAndFieldDetails() throws Exception {
        var invalid = post("/api/auth/login", "{\"username\":\"\",\"password\":\"\"}", null);
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.raw()).contains("VALIDATION_FAILED", "username", "password");
        assertThat(post("/api/auth/login", "{broken", null).raw()).contains("BAD_REQUEST");
    }
}
