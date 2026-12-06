package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.LoginThrottle;
import com.guest.auth.Role;
import com.guest.user.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the real application against one MySQL container shared by all test classes. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "guest.bootstrap-admin.username=admin",
        "guest.bootstrap-admin.password=admin-test-password"
})
abstract class IntegrationTest {
    static final String ADMIN_PASSWORD = "admin-test-password";
    static final String STAFF_PASSWORD = "staff-password";

    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.0");

    static {
        MYSQL.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        // Gateways point at a fake on this machine; the scheduler is off so tests decide when links are checked.
        registry.add("guest.payments.reconciler-enabled", () -> "false");
        registry.add("guest.payments.live-mode", () -> "false");
        registry.add("guest.payments.return-base-url", () -> "http://192.168.1.50:8085");
        registry.add("guest.payments.stripe.secret-key", () -> "sk_test_fake");
        registry.add("guest.payments.stripe.base-url", FakeGateways::url);
        registry.add("guest.payments.myfatoorah.api-key", () -> "fake-token");
        registry.add("guest.payments.myfatoorah.base-url", FakeGateways::url);
        registry.add("guest.payments.myfatoorah.account-currency", () -> "SAR");
    }

    @LocalServerPort int port;
    @Autowired UserRepository users;
    @Autowired BCryptPasswordEncoder encoder;
    @Autowired LoginThrottle throttle;
    @Autowired JdbcClient jdbc;

    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    record Reply(int status, JsonNode body, String raw) {
        String code() { return body.path("code").asString(""); }
    }

    @BeforeEach
    void resetDatabase() {
        throttle.clear();
        // Guest accounts point at guest profiles, and guest profiles at the users who made them.
        jdbc.sql("UPDATE users SET guest_id = NULL").update();
        for (String table : new String[] {"user_sessions", "audit_log", "payment_links", "payments WHERE corrects_id IS NOT NULL",
                "payments", "charges", "reservations", "guests", "rooms", "room_types"}) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        jdbc.sql("DELETE FROM users WHERE username <> 'admin'").update();
        if (users.count() == 0) users.create("admin", "Administrator", encoder.encode(ADMIN_PASSWORD), Role.ADMIN);
        jdbc.sql("UPDATE users SET password_hash = ?, full_name = 'Administrator', role = 'ADMIN', active = TRUE")
                .param(encoder.encode(ADMIN_PASSWORD)).update();
        jdbc.sql("UPDATE hotel_settings SET stripe_enabled = FALSE, myfatoorah_enabled = FALSE").update();
        jdbc.sql("UPDATE hotel_settings SET hotel_name_en = 'My Hotel', hotel_name_ar = NULL, "
                + "currency_code = 'SAR', time_zone = 'Asia/Riyadh', version = 0").update();
    }

    String admin() throws Exception {
        return token("admin", ADMIN_PASSWORD);
    }

    String staff(String username, Role role) throws Exception {
        users.create(username, username, encoder.encode(STAFF_PASSWORD), role);
        return token(username, STAFF_PASSWORD);
    }

    String token(String username, String password) throws Exception {
        Reply reply = login(username, password);
        assertThat(reply.status()).isEqualTo(200);
        return reply.body().path("token").asString();
    }

    Reply login(String username, String password) throws Exception {
        return post("/api/auth/login", Map.of("username", username, "password", password), null);
    }

    HttpRequest.Builder request(String path, String token) {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder;
    }

    Reply get(String path, String token) throws Exception {
        return send(request(path, token).GET());
    }

    /** {@code body} is sent as given if it is text, otherwise turned into JSON. */
    Reply post(String path, Object body, String token) throws Exception {
        return send(request(path, token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(text(body))));
    }

    Reply put(String path, Object body, String token) throws Exception {
        return send(request(path, token).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(text(body))));
    }

    private String text(Object body) {
        return body instanceof String s ? s : json.writeValueAsString(body);
    }

    Reply send(HttpRequest.Builder builder) throws Exception {
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        String raw = response.body();
        return new Reply(response.statusCode(), json.readTree(raw.isEmpty() ? "{}" : raw), raw);
    }
}
