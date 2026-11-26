package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.Role;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

/** Settings, rooms, guests and user management. */
class HotelSetupTest extends IntegrationTest {

    // ---------- permissions ----------

    @Test
    void eachRoleReachesOnlyWhatItMay() throws Exception {
        String admin = admin();
        long type = createType(admin, "Single");
        String reception = staff("reception", Role.RECEPTIONIST);
        String viewer = staff("viewer", Role.VIEWER);

        for (String token : List.of(reception, viewer)) {
            assertThat(get("/api/rooms", token).status()).isEqualTo(200);
            assertThat(get("/api/room-types", token).status()).isEqualTo(200);
            assertThat(get("/api/settings", token).status()).isEqualTo(200);
            assertThat(post("/api/rooms", room("101", type), token).status()).isEqualTo(403);
            assertThat(post("/api/room-types", Map.of("nameEn", "Suite"), token).status()).isEqualTo(403);
            assertThat(put("/api/settings", settings("SAR", 0), token).status()).isEqualTo(403);
            assertThat(post("/api/users", user("intruder", "ADMIN"), token).status()).isEqualTo(403);
            assertThat(post("/api/users/1/password", Map.of("newPassword", "taken-over-1"), token).status()).isEqualTo(403);
        }
        assertThat(post("/api/guests", guest("Lina", "0501234567"), reception).status()).isEqualTo(201);
        assertThat(get("/api/guests", viewer).status()).isEqualTo(403);
        assertThat(get("/api/guests/1", viewer).status()).isEqualTo(403);
        assertThat(post("/api/guests", guest("Omar", "0501234567"), viewer).status()).isEqualTo(403);
    }

    // ---------- rooms ----------

    @Test
    void adminCreatesEditsAndDeactivatesRooms() throws Exception {
        String admin = admin();
        long type = createType(admin, "Double");
        var created = post("/api/rooms", room("101", type), admin);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("status").asString()).isEqualTo("CLEAN");
        long id = created.body().path("id").asLong();

        var change = new HashMap<>(room("101A", type));
        change.put("defaultPriceMinor", 30000);
        change.put("active", false);
        change.put("version", 0);
        var updated = put("/api/rooms/" + id, change, admin);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().path("defaultPriceMinor").asLong()).isEqualTo(30000);

        assertThat(get("/api/rooms", admin).body().size()).isZero();
        assertThat(get("/api/rooms?includeInactive=true", admin).body().size()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT details FROM audit_log WHERE action = 'ROOM_UPDATED'").query(String.class).single())
                .contains("price 25000 -> 30000", "active true -> false");
    }

    @Test
    void roomNumbersAreUniqueAndInputIsChecked() throws Exception {
        String admin = admin();
        long type = createType(admin, "Single");
        assertThat(post("/api/rooms", room("101", type), admin).status()).isEqualTo(201);
        assertThat(post("/api/rooms", room(" 101 ", type), admin).code()).isEqualTo("DUPLICATE_ROOM_NUMBER");
        assertThat(post("/api/room-types", Map.of("nameEn", "single"), admin).code()).isEqualTo("DUPLICATE_ROOM_TYPE");

        var bad = new HashMap<>(room("102", type));
        bad.put("capacity", 0);
        bad.put("defaultPriceMinor", -1);
        var reply = post("/api/rooms", bad, admin);
        assertThat(reply.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(reply.raw()).contains("capacity", "defaultPriceMinor");
        assertThat(post("/api/rooms", room("102", 999_999), admin).code()).isEqualTo("ROOM_TYPE_UNAVAILABLE");
        assertThat(get("/api/rooms?status=BROKEN", admin).status()).isEqualTo(400);
    }

    @Test
    void aStaleEditDoesNotOverwriteANewerOne() throws Exception {
        String admin = admin();
        long type = createType(admin, "Single");
        long id = post("/api/rooms", room("101", type), admin).body().path("id").asLong();
        var change = new HashMap<>(room("101", type));
        change.put("active", true);
        change.put("version", 0);
        assertThat(put("/api/rooms/" + id, change, admin).status()).isEqualTo(200);
        assertThat(put("/api/rooms/" + id, change, admin).code()).isEqualTo("STALE_DATA");
    }

    @Test
    void receptionistMayOnlyTurnADirtyRoomClean() throws Exception {
        String admin = admin();
        long id = post("/api/rooms", room("101", createType(admin, "Single")), admin).body().path("id").asLong();
        String reception = staff("reception", Role.RECEPTIONIST);
        String viewer = staff("viewer", Role.VIEWER);
        String path = "/api/rooms/" + id + "/status";

        assertThat(post(path, status("DIRTY", 0), reception).status()).isEqualTo(403);
        assertThat(post(path, status("MAINTENANCE", 0), reception).status()).isEqualTo(403);
        assertThat(post(path, status("DIRTY", 0), admin).status()).isEqualTo(200);
        assertThat(post(path, status("CLEAN", 1), viewer).status()).isEqualTo(403);
        assertThat(post(path, status("CLEAN", 1), reception).body().path("status").asString()).isEqualTo("CLEAN");
        assertThat(post(path, status("MAINTENANCE", 2), admin).status()).isEqualTo(200);
        assertThat(post(path, status("CLEAN", 3), reception).status()).isEqualTo(403);
    }

    // ---------- settings ----------

    @Test
    void settingsAreValidatedAndCurrencyDecimalsLockOnceRoomsExist() throws Exception {
        String admin = admin();
        assertThat(put("/api/settings", settings("XXQ", 0), admin).code()).isEqualTo("INVALID_CURRENCY");
        var badZone = new HashMap<>(settings("SAR", 0));
        badZone.put("timeZone", "Mars/Base");
        assertThat(put("/api/settings", badZone, admin).code()).isEqualTo("INVALID_TIME_ZONE");

        var kuwaiti = put("/api/settings", settings("KWD", 0), admin);
        assertThat(kuwaiti.body().path("currencyDecimals").asInt()).isEqualTo(3);
        assertThat(put("/api/settings", settings("SAR", 0), admin).code()).isEqualTo("STALE_DATA");
        assertThat(put("/api/settings", settings("SAR", 1), admin).status()).isEqualTo(200);

        long type = createType(admin, "Single");
        assertThat(post("/api/rooms", room("101", type), admin).status()).isEqualTo(201);
        assertThat(put("/api/settings", settings("KWD", 2), admin).code()).isEqualTo("CURRENCY_DECIMALS_LOCKED");
        assertThat(put("/api/settings", settings("USD", 2), admin).status()).isEqualTo(200);
        // A form opened before the currency changed must not save its price.
        assertThat(post("/api/rooms", room("102", type), admin).code()).isEqualTo("CURRENCY_CHANGED");
    }

    // ---------- guests ----------

    @Test
    void guestsAreFoundByNameOrPhone() throws Exception {
        String reception = staff("reception", Role.RECEPTIONIST);
        post("/api/guests", guest("Lina Haddad", "+966 50 123 4567"), reception);
        post("/api/guests", guest("محمد العلي", "٠٥٥٩٨٧٦٥٤٣"), reception);
        post("/api/guests", guest("100% Test_Name", "0111111111"), reception);

        assertThat(total("lina", reception)).isEqualTo(1);
        assertThat(total("محمد", reception)).isEqualTo(1);
        assertThat(total("50123", reception)).isEqualTo(1);
        assertThat(total("050 123", reception)).isZero(); // stored with the country code
        assertThat(total("0559876", reception)).isEqualTo(1); // Western digits find Arabic ones
        assertThat(total("%", reception)).isEqualTo(1); // not a wildcard
        assertThat(total("_", reception)).isEqualTo(1);
        assertThat(total("' OR 1=1 --", reception)).isZero();
        assertThat(total("", reception)).isEqualTo(3);

        var page = get("/api/guests?size=2&page=1", reception).body();
        assertThat(page.path("items").size()).isEqualTo(1);
    }

    @Test
    void guestProfileIsEditedAndSensitiveFieldsStayOutOfListsAndAudit() throws Exception {
        String reception = staff("reception", Role.RECEPTIONIST);
        var request = new HashMap<String, Object>(guest("Lina Haddad", "0501234567"));
        request.put("identificationType", "PASSPORT");
        request.put("identificationNumber", "P1234567");
        request.put("nationality", "jo");
        request.put("email", "  ");
        var created = post("/api/guests", request, reception);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("nationality").asString()).isEqualTo("JO");
        assertThat(created.body().path("email").isNull()).isTrue();
        long id = created.body().path("id").asLong();

        assertThat(get("/api/guests", reception).raw()).doesNotContain("P1234567");
        assertThat(get("/api/guests/" + id, reception).raw()).contains("P1234567");

        request.put("fullName", "Lina H.");
        request.put("version", 0);
        assertThat(put("/api/guests/" + id, request, reception).status()).isEqualTo(200);
        assertThat(put("/api/guests/" + id, request, reception).code()).isEqualTo("STALE_DATA");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'GUEST' AND details IS NOT NULL")
                .query(Long.class).single()).isZero();
    }

    @Test
    void invalidGuestDetailsAreRefused() throws Exception {
        String admin = admin();
        assertThat(post("/api/guests", guest("", "0501234567"), admin).code()).isEqualTo("VALIDATION_FAILED");
        assertThat(post("/api/guests", guest("Lina", "abc"), admin).code()).isEqualTo("INVALID_PHONE");
        var request = new HashMap<String, Object>(guest("Lina", "0501234567"));
        request.put("nationality", "ZZ");
        assertThat(post("/api/guests", request, admin).code()).isEqualTo("INVALID_NATIONALITY");
        request.put("nationality", null);
        request.put("email", "not-an-email");
        assertThat(post("/api/guests", request, admin).code()).isEqualTo("VALIDATION_FAILED");
        assertThat(get("/api/guests/999999", admin).status()).isEqualTo(404);
    }

    // ---------- users ----------

    @Test
    void adminManagesUsersAndAccessChangesApplyAtOnce() throws Exception {
        String admin = admin();
        var created = post("/api/users", user("sara", "RECEPTIONIST"), admin);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.raw()).doesNotContain("password");
        long id = created.body().path("id").asLong();
        assertThat(post("/api/users", user("SARA", "VIEWER"), admin).code()).isEqualTo("DUPLICATE_USERNAME");

        String sara = token("sara", STAFF_PASSWORD);
        assertThat(put("/api/users/" + id, access("VIEWER", true), admin).status()).isEqualTo(200);
        assertThat(get("/api/auth/me", sara).status()).isEqualTo(401);

        sara = token("sara", STAFF_PASSWORD);
        assertThat(post("/api/users/" + id + "/password", Map.of("newPassword", "reset-password"), admin).status())
                .isEqualTo(204);
        assertThat(get("/api/auth/me", sara).status()).isEqualTo(401);
        assertThat(login("sara", "reset-password").status()).isEqualTo(200);

        assertThat(put("/api/users/" + id, access("VIEWER", false), admin).status()).isEqualTo(200);
        assertThat(login("sara", "reset-password").status()).isEqualTo(401);
    }

    @Test
    void adminCannotRemoveTheirOwnAccess() throws Exception {
        String admin = admin();
        long me = get("/api/auth/me", admin).body().path("id").asLong();
        assertThat(put("/api/users/" + me, access("VIEWER", true), admin).code()).isEqualTo("CANNOT_CHANGE_OWN_ACCESS");
        assertThat(put("/api/users/" + me, access("ADMIN", false), admin).code()).isEqualTo("CANNOT_CHANGE_OWN_ACCESS");
        assertThat(put("/api/users/" + me, access("ADMIN", true), admin).status()).isEqualTo(200);
        assertThat(post("/api/users/" + me + "/password", Map.of("newPassword", "another-password"), admin).code())
                .isEqualTo("USE_CHANGE_PASSWORD");
    }

    @Test
    void twoAdminsDeactivatingEachOtherAtOnceLeaveOne() throws Exception {
        String first = admin();
        long firstId = get("/api/auth/me", first).body().path("id").asLong();
        String second = staff("second", Role.ADMIN);
        long secondId = get("/api/auth/me", second).body().path("id").asLong();

        for (int round = 0; round < 10; round++) {
            jdbc.sql("UPDATE users SET active = TRUE").update();
            String a = token("admin", ADMIN_PASSWORD);
            String b = token("second", STAFF_PASSWORD);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var x = pool.submit(() -> put("/api/users/" + secondId, access("ADMIN", false), a).status());
                var y = pool.submit(() -> put("/api/users/" + firstId, access("ADMIN", false), b).status());
                // The loser is refused (403), or its session is already gone (401).
                assertThat(List.of(x.get(), y.get())).containsOnlyOnce(200).containsAnyOf(401, 403);
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND active").query(Long.class).single())
                    .isEqualTo(1);
        }
    }

    // ---------- helpers ----------

    private long createType(String token, String name) throws Exception {
        var reply = post("/api/room-types", Map.of("nameEn", name), token);
        assertThat(reply.status()).isEqualTo(201);
        return reply.body().path("id").asLong();
    }

    private static Map<String, Object> room(String number, long type) {
        return Map.of("roomNumber", number, "roomTypeId", type, "capacity", 2,
                "defaultPriceMinor", 25000, "currencyCode", "SAR");
    }

    private static Map<String, Object> status(String status, int version) {
        return Map.of("status", status, "version", version);
    }

    private static Map<String, Object> settings(String currency, int version) {
        return Map.of("hotelNameEn", "My Hotel", "currencyCode", currency, "timeZone", "Asia/Riyadh", "version", version);
    }

    private static Map<String, Object> guest(String name, String phone) {
        return Map.of("fullName", name, "phone", phone);
    }

    private static Map<String, Object> user(String username, String role) {
        return Map.of("username", username, "fullName", username, "role", role, "password", STAFF_PASSWORD);
    }

    private static Map<String, Object> access(String role, boolean active) {
        return Map.of("fullName", "Name", "role", role, "active", active);
    }

    private long total(String query, String token) throws Exception {
        return get("/api/guests?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8), token)
                .body().path("total").asLong();
    }
}
