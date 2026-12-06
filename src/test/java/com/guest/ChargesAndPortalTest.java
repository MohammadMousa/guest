package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.Role;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Bill additions (any staff, while the guest stays) and the guest's own online booking. */
class ChargesAndPortalTest extends IntegrationTest {
    private static final int RATE = 20000;
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Riyadh"));
    private String admin;
    private long type;
    private long room;
    private long guest;

    @BeforeEach
    void hotel() throws Exception {
        admin = admin();
        type = id(post("/api/room-types", Map.of("nameEn", "Double", "nameAr", "مزدوجة"), admin));
        room = id(post("/api/rooms", Map.of("roomNumber", "101", "roomTypeId", type, "capacity", 2,
                "defaultPriceMinor", RATE, "currencyCode", "SAR"), admin));
        guest = id(post("/api/guests", Map.of("fullName", "Lina Haddad", "phone", "0501234567"), admin));
    }

    // ---------- bill additions ----------

    @Test
    void anEmployeeAddsChargesOnlyWhileTheGuestStaysAndTheyJoinTheBill() throws Exception {
        String employee = staff("yousef", Role.EMPLOYEE);
        long stay = book(0, 2);
        assertThat(charge(employee, stay, 2, 4500).code()).isEqualTo("NOT_IN_HOUSE");

        checkIn(stay);
        var added = charge(employee, stay, 2, 4500);
        assertThat(added.status()).as(added.raw()).isEqualTo(201);
        assertThat(added.body().path("amountMinor").asLong()).isEqualTo(9000);
        assertThat(added.body().path("recordedBy").asString()).isEqualTo("yousef");

        var reservation = get("/api/reservations/" + stay, admin).body();
        assertThat(reservation.path("money").path("extrasMinor").asLong()).isEqualTo(9000);
        assertThat(reservation.path("money").path("chargeMinor").asLong()).isEqualTo(2 * RATE + 9000);
        assertThat(reservation.path("money").path("balanceMinor").asLong()).isEqualTo(2 * RATE + 9000);

        var quote = get("/api/reservations/" + stay + "/check-out", admin).body();
        assertThat(quote.path("finalTotalMinor").asLong()).isEqualTo(RATE);
        assertThat(quote.path("extrasMinor").asLong()).isEqualTo(9000);
        assertThat(quote.path("balanceMinor").asLong()).isEqualTo(RATE + 9000);

        // Once the guest has left, the bill is closed.
        assertThat(post("/api/reservations/" + stay + "/check-out", Map.of("version", reservation.path("version").asInt(),
                "expectedTotalMinor", RATE, "expectedBalanceMinor", RATE + 9000), admin).status()).isEqualTo(200);
        assertThat(charge(employee, stay, 1, 100).code()).isEqualTo("NOT_IN_HOUSE");
    }

    @Test
    void aRepeatedRequestAddsTheChargeOnce() throws Exception {
        String employee = staff("yousef", Role.EMPLOYEE);
        long stay = book(0, 2);
        checkIn(stay);
        var body = chargeBody(1, 3000);
        assertThat(post("/api/reservations/" + stay + "/charges", body, employee).status()).isEqualTo(201);
        assertThat(post("/api/reservations/" + stay + "/charges", body, employee).status()).isEqualTo(201);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM charges").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void onlyAnAdminVoidsAChargeAndTheBillGoesDown() throws Exception {
        String employee = staff("yousef", Role.EMPLOYEE);
        String reception = staff("reception", Role.RECEPTIONIST);
        long stay = book(0, 2);
        checkIn(stay);
        long charge = id(charge(employee, stay, 1, 5000));

        assertThat(post("/api/charges/" + charge + "/void", Map.of("reason", "Wrong room"), employee).status())
                .isEqualTo(403);
        assertThat(post("/api/charges/" + charge + "/void", Map.of("reason", "Wrong room"), reception).status())
                .isEqualTo(403);
        var voided = post("/api/charges/" + charge + "/void", Map.of("reason", "Wrong room"), admin);
        assertThat(voided.status()).as(voided.raw()).isEqualTo(200);
        assertThat(voided.body().path("voided").asBoolean()).isTrue();
        assertThat(post("/api/charges/" + charge + "/void", Map.of("reason", "Again"), admin).code())
                .isEqualTo("ALREADY_VOIDED");
        assertThat(get("/api/reservations/" + stay, admin).body().path("money").path("extrasMinor").asLong())
                .isZero();
    }

    @Test
    void anEmployeeSeesRoomsAndAdditionsButNeitherGuestsDetailsNorMoney() throws Exception {
        String employee = staff("yousef", Role.EMPLOYEE);
        long stay = book(0, 2);
        checkIn(stay);

        assertThat(get("/api/in-house", employee).body().get(0).path("roomNumber").asString()).isEqualTo("101");
        assertThat(get("/api/settings", employee).status()).isEqualTo(200);
        for (String path : new String[] {"/api/reservations", "/api/guests", "/api/payments", "/api/dashboard",
                "/api/reports/financial", "/api/users", "/api/availability/overview"}) {
            assertThat(get(path, employee).status()).as(path).isEqualTo(403);
        }
        assertThat(post("/api/reservations/" + stay + "/payments", Map.of("amountMinor", 100, "currencyCode", "SAR",
                "method", "CASH", "requestKey", UUID.randomUUID().toString()), employee).status()).isEqualTo(403);
    }

    @Test
    void chargesCountAsRevenueSeparatelyFromAccommodation() throws Exception {
        long stay = book(0, 2);
        checkIn(stay);
        charge(admin, stay, 3, 1000);
        var quote = get("/api/reservations/" + stay + "/check-out", admin).body();
        post("/api/reservations/" + stay + "/check-out", Map.of("version", quote.path("version").asInt(),
                "expectedTotalMinor", quote.path("finalTotalMinor").asLong(),
                "expectedBalanceMinor", quote.path("balanceMinor").asLong()), admin);

        var revenue = get("/api/reports/financial", admin).body().path("revenue");
        assertThat(revenue.path("accommodationMinor").asLong()).isEqualTo(RATE);
        assertThat(revenue.path("extrasMinor").asLong()).isEqualTo(3000);
        assertThat(revenue.path("totalMinor").asLong()).isEqualTo(RATE + 3000);
    }

    // ---------- the guest's own account ----------

    @Test
    void aGuestSignsUpAndBooksAndTheBookingWaitsForApproval() throws Exception {
        String me = signUp("sophie");
        long stayId = bookOnline(me, 3, 5);
        var stay = get("/api/reservations/" + stayId, admin).body();
        assertThat(stay.path("status").asString()).isEqualTo("RESERVED");
        assertThat(stay.path("approval").asString()).isEqualTo("PENDING");
        assertThat(stay.path("source").asString()).isEqualTo("ONLINE");
        assertThat(stay.path("nightlyRateMinor").asLong()).isEqualTo(RATE);

        // It holds the room: staff cannot book the same nights.
        assertThat(post("/api/reservations", Map.of("guestId", guest, "roomId", room,
                "checkIn", today.plusDays(3).toString(), "checkOut", today.plusDays(5).toString(),
                "nightlyRateMinor", RATE, "currencyCode", "SAR"), admin).code()).isEqualTo("ROOM_NOT_AVAILABLE");
        // And it cannot be checked in before the hotel approves it.
        jdbc.sql("UPDATE reservations SET check_in = ?, check_out = ?, total_minor = 2 * nightly_rate_minor")
                .params(today, today.plusDays(2)).update();
        assertThat(post("/api/reservations/" + stayId + "/check-in", Map.of("version", 0), admin).code())
                .isEqualTo("AWAITING_APPROVAL");

        var approved = post("/api/reservations/" + stayId + "/approve", Map.of("version", 0), admin);
        assertThat(approved.status()).as(approved.raw()).isEqualTo(200);
        assertThat(approved.body().path("approval").asString()).isEqualTo("APPROVED");
        assertThat(approved.body().path("approvedBy").asString()).isEqualTo("Administrator");
        assertThat(post("/api/reservations/" + stayId + "/approve", Map.of("version", 1), admin).code())
                .isEqualTo("INVALID_STATUS_CHANGE");
        assertThat(post("/api/reservations/" + stayId + "/check-in", Map.of("version", 1), admin).status())
                .isEqualTo(200);
    }

    @Test
    void payingAnOnlineBookingInFullApprovesItByItself() throws Exception {
        String me = signUp("sophie");
        long stayId = bookOnline(me, 3, 5);
        String reception = staff("reception", Role.RECEPTIONIST);
        post("/api/reservations/" + stayId + "/payments", Map.of("amountMinor", RATE, "currencyCode", "SAR",
                "method", "CARD", "requestKey", UUID.randomUUID().toString()), reception);
        assertThat(get("/api/reservations/" + stayId, admin).body().path("approval").asString())
                .as("part payment").isEqualTo("PENDING");
        post("/api/reservations/" + stayId + "/payments", Map.of("amountMinor", RATE, "currencyCode", "SAR",
                "method", "CASH", "requestKey", UUID.randomUUID().toString()), reception);
        assertThat(get("/api/reservations/" + stayId, admin).body().path("approval").asString())
                .isEqualTo("APPROVED");
    }

    @Test
    void aGuestSeesOnlyTheirOwnBookingsAndNothingOfTheStaffSide() throws Exception {
        String sophie = signUp("sophie");
        String omar = signUp("omar");
        long sophiesStay = bookOnline(sophie, 3, 5);
        long deskStay = book(7, 9);

        assertThat(get("/api/portal/reservations", sophie).body()).hasSize(1);
        assertThat(get("/api/portal/reservations", omar).body()).isEmpty();
        assertThat(post("/api/portal/reservations/" + sophiesStay + "/cancel", Map.of("version", 0), omar).status())
                .isEqualTo(404);
        assertThat(post("/api/portal/reservations/" + deskStay + "/cancel", Map.of("version", 0), omar).status())
                .isEqualTo(404);
        for (String path : new String[] {"/api/reservations", "/api/guests", "/api/rooms", "/api/dashboard",
                "/api/payments", "/api/users", "/api/availability/overview", "/api/in-house", "/api/charges"}) {
            assertThat(get(path, sophie).status()).as(path).isEqualTo(403);
        }
        // Staff cannot use the guest's endpoints either.
        assertThat(get("/api/portal/reservations", admin).status()).isEqualTo(403);

        assertThat(post("/api/portal/reservations/" + sophiesStay + "/cancel", Map.of("version", 0), sophie).status())
                .isEqualTo(200);
        assertThat(get("/api/portal/reservations", sophie).body().get(0).path("status").asString())
                .isEqualTo("CANCELLED");
    }

    @Test
    void aGuestBooksTheKindOfRoomAndTheHotelPicksTheNumberUntilSoldOut() throws Exception {
        String sophie = signUp("sophie");
        var offers = get("/api/portal/offers?checkIn=" + today.plusDays(3) + "&checkOut=" + today.plusDays(5), sophie);
        assertThat(offers.status()).as(offers.raw()).isEqualTo(200);
        assertThat(offers.body()).hasSize(1);
        assertThat(offers.body().get(0).path("totalMinor").asLong()).isEqualTo(2 * RATE);
        assertThat(offers.body().get(0).path("roomsLeft").asInt()).isEqualTo(1);

        bookOnline(sophie, 3, 5);
        assertThat(get("/api/portal/offers?checkIn=" + today.plusDays(3) + "&checkOut=" + today.plusDays(5), sophie)
                .body()).isEmpty();
        var again = post("/api/portal/reservations", bookBody(3, 5), sophie);
        assertThat(again.code()).isEqualTo("SOLD_OUT");
        // Check-out day is free for the next guest.
        assertThat(get("/api/portal/offers?checkIn=" + today.plusDays(5) + "&checkOut=" + today.plusDays(6), sophie)
                .body()).hasSize(1);
    }

    @Test
    void signUpOpensOnlyAGuestAccountAndStaffCannotMakeOne() throws Exception {
        var reply = post("/api/auth/sign-up", signUpBody("sophie"), null);
        assertThat(reply.status()).as(reply.raw()).isEqualTo(201);
        assertThat(reply.body().path("user").path("role").asString()).isEqualTo("GUEST");
        assertThat(reply.body().path("user").path("permissions")).hasSize(1);
        assertThat(post("/api/auth/sign-up", signUpBody("sophie"), null).code()).isEqualTo("DUPLICATE_USERNAME");
        assertThat(post("/api/auth/sign-up", Map.of("fullName", "X", "phone", "0501234567", "username", "weak1",
                "password", "short"), null).status()).isEqualTo(400);

        // The staff user list leaves guests out, and an admin cannot create or promote one.
        assertThat(get("/api/users", admin).body()).hasSize(1);
        assertThat(post("/api/users", Map.of("username", "fake", "fullName", "Fake", "role", "GUEST",
                "password", "long-enough-password"), admin).code()).isEqualTo("GUEST_ACCOUNT");
        // A guest cannot book in the past, however the request is built.
        String sophie = token("sophie", STAFF_PASSWORD);
        assertThat(post("/api/portal/reservations", bookBody(-2, 1), sophie).code()).isEqualTo("CHECK_IN_IN_PAST");
    }

    // ---------- helpers ----------

    private static long id(Reply reply) {
        assertThat(reply.status()).as(reply.raw()).isBetween(200, 201);
        return reply.body().path("id").asLong();
    }

    private Map<String, Object> stayBody(int from, int to) {
        return new HashMap<>(Map.of("guestId", guest, "roomId", room, "checkIn", today.plusDays(from).toString(),
                "checkOut", today.plusDays(to).toString(), "nightlyRateMinor", RATE, "currencyCode", "SAR"));
    }

    private long book(int from, int to) throws Exception {
        return id(post("/api/reservations", stayBody(from, to), admin));
    }

    private void checkIn(long stay) throws Exception {
        jdbc.sql("UPDATE reservations SET check_in = ?, check_out = ?, total_minor = 2 * nightly_rate_minor WHERE id = ?")
                .params(today, today.plusDays(2), stay).update();
        assertThat(post("/api/reservations/" + stay + "/check-in", Map.of("version", 0), admin).status()).isEqualTo(200);
    }

    private Map<String, Object> chargeBody(int quantity, long price) {
        return new HashMap<>(Map.of("category", "ROOM_SERVICE", "description", "Club sandwich", "quantity", quantity,
                "unitPriceMinor", price, "currencyCode", "SAR", "requestKey", "same-key-for-a-retry"));
    }

    private Reply charge(String token, long stay, int quantity, long price) throws Exception {
        var body = chargeBody(quantity, price);
        body.put("requestKey", UUID.randomUUID().toString());
        return post("/api/reservations/" + stay + "/charges", body, token);
    }

    private Map<String, Object> signUpBody(String username) {
        return Map.of("fullName", "Sophie Laurent", "phone", "+33 6 78 21 45 09", "username", username,
                "password", STAFF_PASSWORD);
    }

    private String signUp(String username) throws Exception {
        var reply = post("/api/auth/sign-up", Map.of("fullName", username + " Guest", "phone", "0501234567",
                "username", username, "password", STAFF_PASSWORD), null);
        assertThat(reply.status()).as(reply.raw()).isEqualTo(201);
        return reply.body().path("token").asString();
    }

    private Map<String, Object> bookBody(int from, int to) {
        return new HashMap<>(Map.of("roomTypeId", type, "capacity", 2, "nightlyRateMinor", RATE,
                "checkIn", today.plusDays(from).toString(), "checkOut", today.plusDays(to).toString(),
                "currencyCode", "SAR"));
    }

    private long bookOnline(String token, int from, int to) throws Exception {
        return id(post("/api/portal/reservations", bookBody(from, to), token));
    }
}
