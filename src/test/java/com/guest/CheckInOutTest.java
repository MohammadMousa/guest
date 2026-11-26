package com.guest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.guest.auth.Role;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

class CheckInOutTest extends IntegrationTest {
    private static final ZoneId HOTEL = ZoneId.of("Asia/Riyadh");
    private static final int RATE = 20000;
    private final LocalDate today = LocalDate.now(HOTEL);
    private String admin;
    private long type;
    private long room;
    private long guest;

    @BeforeEach
    void hotel() throws Exception {
        admin = admin();
        type = id(post("/api/room-types", Map.of("nameEn", "Double"), admin));
        room = createRoom("101");
        guest = id(post("/api/guests", Map.of("fullName", "Lina Haddad", "phone", "0501234567"), admin));
    }

    // ---------- check-in ----------

    @Test
    void checkInRecordsWhoAndWhenInHotelTime() throws Exception {
        long booked = book(room, 0, 3);
        var reply = checkIn(booked, 0);

        assertThat(reply.status()).as(reply.raw()).isEqualTo(200);
        assertThat(reply.body().path("status").asString()).isEqualTo("CHECKED_IN");
        var stayed = reply.body().path("stayed");
        assertThat(stayed.path("checkedInBy").asString()).isEqualTo("Administrator");
        Instant at = Instant.parse(stayed.path("checkedInAt").asString());
        assertThat(Duration.between(at, Instant.now()).abs()).isLessThan(Duration.ofMinutes(1));
        var local = LocalDateTime.parse(stayed.path("checkedInLocal").asString(),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        assertThat(Duration.between(local.atZone(HOTEL).toInstant(), Instant.now()).abs())
                .isLessThan(Duration.ofMinutes(2));
        assertThat(stayed.path("finalTotalMinor").isNull()).isTrue();
        assertThat(overview().path("occupancy").asString()).isEqualTo("OCCUPIED");
    }

    @Test
    void checkInIsOnlyAllowedBetweenTheBookedDates() throws Exception {
        long tomorrow = book(room, 1, 3);
        assertThat(checkIn(tomorrow, 0).code()).isEqualTo("CHECK_IN_TOO_EARLY");

        // A stay that ended without the guest arriving.
        dates(tomorrow, -3, 0);
        assertThat(checkIn(tomorrow, 0).code()).isEqualTo("CHECK_IN_TOO_LATE");

        // A late arrival, still inside the stay.
        dates(tomorrow, -2, 1);
        assertThat(checkIn(tomorrow, 0).status()).isEqualTo(200);
    }

    @Test
    void checkInNeedsACleanRoomThatIsNotUnderMaintenance() throws Exception {
        long booked = book(room, 0, 2);
        roomStatus("DIRTY");
        assertThat(checkIn(booked, 0).code()).isEqualTo("ROOM_NOT_CLEAN");
        roomStatus("MAINTENANCE");
        assertThat(checkIn(booked, 0).code()).isEqualTo("ROOM_IN_MAINTENANCE");
        roomStatus("CLEAN");
        assertThat(checkIn(booked, 0).status()).isEqualTo(200);
    }

    @Test
    void anArrivalWaitsUntilThePreviousGuestHasCheckedOut() throws Exception {
        long departing = book(room, 0, 1);
        checkIn(departing, 0);
        dates(departing, -2, 0); // due out today, not yet gone
        long arriving = book(room, 0, 2);

        assertThat(checkIn(arriving, 0).code()).isEqualTo("ROOM_STILL_OCCUPIED");
        assertThat(checkOut(departing, 1, 2 * RATE).status()).isEqualTo(200);
        assertThat(checkIn(arriving, 0).code()).isEqualTo("ROOM_NOT_CLEAN");
        roomStatus("CLEAN");
        assertThat(checkIn(arriving, 0).status()).isEqualTo(200);
    }

    @Test
    void theDatabaseItselfRefusesTwoCheckedInGuestsInOneRoom() throws Exception {
        book(room, 0, 2);
        book(room, 5, 7);
        assertThatThrownBy(() -> jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN'").update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void checkingInTheSameReservationTwiceAtOnceHappensOnce() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.sql("DELETE FROM reservations").update();
            long booked = book(room, 0, 2);
            var replies = atOnce(List.of(() -> checkIn(booked, 0), () -> checkIn(booked, 0)));
            assertThat(replies).extracting(Reply::status).containsExactlyInAnyOrder(200, 409);
        }
    }

    // ---------- invalid status changes ----------

    @Test
    void invalidStatusChangesAreRejected() throws Exception {
        long booked = book(room, 0, 2);
        assertThat(checkOut(booked, 0, RATE).code()).isEqualTo("INVALID_STATUS_CHANGE");
        assertThat(extend(booked, 4, 0).code()).isEqualTo("INVALID_STATUS_CHANGE");
        assertThat(get("/api/reservations/" + booked + "/check-out", admin).code()).isEqualTo("INVALID_STATUS_CHANGE");

        checkIn(booked, 0);
        assertThat(checkIn(booked, 1).code()).isEqualTo("INVALID_STATUS_CHANGE");
        assertThat(post("/api/reservations/" + booked + "/cancel", Map.of("version", 1), admin).code())
                .isEqualTo("INVALID_STATUS_CHANGE");
        var edit = stay(room, 0, 3);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + booked, edit, admin).code()).isEqualTo("INVALID_STATUS_CHANGE");

        assertThat(checkOut(booked, 1, RATE).status()).isEqualTo(200);
        assertThat(checkIn(booked, 2).code()).isEqualTo("INVALID_STATUS_CHANGE");
        assertThat(checkOut(booked, 2, RATE).code()).isEqualTo("INVALID_STATUS_CHANGE");
        assertThat(extend(booked, 4, 2).code()).isEqualTo("INVALID_STATUS_CHANGE");

        long cancelled = book(room, 20, 22);
        post("/api/reservations/" + cancelled + "/cancel", Map.of("version", 0), admin);
        assertThat(checkIn(cancelled, 1).code()).isEqualTo("INVALID_STATUS_CHANGE");
    }

    // ---------- charges ----------

    @Test
    void sameDayCheckOutChargesOneNightAndKeepsWhatWasBooked() throws Exception {
        long booked = book(room, 0, 5);
        checkIn(booked, 0);

        var quote = get("/api/reservations/" + booked + "/check-out", admin).body();
        assertThat(quote.path("bookedNights").asInt()).isEqualTo(5);
        assertThat(quote.path("chargedNights").asInt()).isEqualTo(1);
        assertThat(quote.path("finalTotalMinor").asLong()).isEqualTo(RATE);
        assertThat(quote.path("early").asBoolean()).isTrue();

        var done = checkOut(booked, 1, RATE);
        assertThat(done.status()).as(done.raw()).isEqualTo(200);
        assertThat(done.body().path("status").asString()).isEqualTo("CHECKED_OUT");
        assertThat(done.body().path("stayed").path("chargedNights").asInt()).isEqualTo(1);
        assertThat(done.body().path("stayed").path("finalTotalMinor").asLong()).isEqualTo(RATE);
        assertThat(done.body().path("stayed").path("checkedOutBy").asString()).isEqualTo("Administrator");
        assertThat(done.body().path("totalMinor").asLong()).isEqualTo(5 * RATE);
        assertThat(done.body().path("checkOut").asString()).isEqualTo(today.plusDays(5).toString());
    }

    @Test
    void chargesCountNightsFromTheBookedArrivalAndNeverExceedTheBooking() throws Exception {
        // {check-in, check-out, nights charged}, as days from today
        int[][] cases = {{-2, 3, 2}, {-3, 0, 3}, {-5, -2, 3}, {0, 1, 1}};
        for (int[] c : cases) {
            jdbc.sql("DELETE FROM reservations").update();
            long booked = book(room, 0, 1);
            jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN' WHERE id = ?").param(booked).update();
            dates(booked, c[0], c[1]);
            var quote = get("/api/reservations/" + booked + "/check-out", admin).body();
            assertThat(quote.path("chargedNights").asInt()).as("%d..%d", c[0], c[1]).isEqualTo(c[2]);
            assertThat(quote.path("overdue").asBoolean()).isEqualTo(c[1] < 0);
        }
    }

    @Test
    void checkOutRefusesAnAmountThatStaffDidNotConfirm() throws Exception {
        long booked = book(room, 0, 5);
        checkIn(booked, 0);
        assertThat(checkOut(booked, 1, 5 * RATE).code()).isEqualTo("CHARGE_CHANGED");
        assertThat(get("/api/reservations/" + booked, admin).body().path("status").asString()).isEqualTo("CHECKED_IN");
        assertThat(roomNow().path("status").asString()).isEqualTo("CLEAN");
    }

    // ---------- room condition ----------

    @Test
    void checkOutLeavesTheRoomDirtyAndOnlyCleaningMakesItClean() throws Exception {
        long booked = book(room, 0, 1);
        checkIn(booked, 0);
        assertThat(roomNow().path("status").asString()).isEqualTo("CLEAN"); // occupancy is separate
        checkOut(booked, 1, RATE);
        assertThat(roomNow().path("status").asString()).isEqualTo("DIRTY");
        assertThat(overview().path("occupancy").asString()).isEqualTo("VACANT");

        String reception = staff("reception", Role.RECEPTIONIST);
        assertThat(post("/api/rooms/" + room + "/status", Map.of("status", "CLEAN", "version", 1), reception)
                .body().path("status").asString()).isEqualTo("CLEAN");
    }

    @Test
    void checkOutDoesNotEndMaintenance() throws Exception {
        long booked = book(room, 0, 1);
        checkIn(booked, 0);
        roomStatus("MAINTENANCE");
        assertThat(checkOut(booked, 1, RATE).status()).isEqualTo(200);
        assertThat(roomNow().path("status").asString()).isEqualTo("MAINTENANCE");
    }

    // ---------- extending and overdue stays ----------

    @Test
    void extendingChecksOnlyTheAddedNightsAndRecalculates() throws Exception {
        long booked = book(room, 0, 2);
        checkIn(booked, 0);
        book(room, 4, 6);

        assertThat(extend(booked, 2, 1).code()).isEqualTo("INVALID_EXTENSION");
        assertThat(extend(booked, 1, 1).code()).isEqualTo("INVALID_EXTENSION");
        assertThat(extend(booked, 5, 1).code()).isEqualTo("ROOM_NOT_AVAILABLE");
        assertThat(extend(booked, 400, 1).code()).isEqualTo("STAY_TOO_LONG");
        var extended = extend(booked, 4, 1); // up to the day the next guest arrives
        assertThat(extended.status()).as(extended.raw()).isEqualTo(200);
        assertThat(extended.body().path("totalMinor").asLong()).isEqualTo(4 * RATE);
        assertThat(extend(booked, 5, 1).code()).isEqualTo("STALE_DATA");
    }

    @Test
    void anOverdueStayIsChargedForExtraNightsOnlyAfterExtending() throws Exception {
        long booked = book(room, 0, 1);
        checkIn(booked, 0);
        dates(booked, -3, -1);

        assertThat(get("/api/reservations/" + booked + "/check-out", admin).body().path("finalTotalMinor").asLong())
                .isEqualTo(2 * RATE);
        assertThat(extend(booked, -1, 1).code()).isEqualTo("INVALID_EXTENSION");
        assertThat(extend(booked, 0, 1).status()).isEqualTo(200);
        assertThat(checkOut(booked, 2, 3 * RATE).status()).isEqualTo(200);
    }

    @Test
    void aMaintenanceRoomCannotBeExtended() throws Exception {
        long booked = book(room, 0, 1);
        checkIn(booked, 0);
        roomStatus("MAINTENANCE");
        assertThat(extend(booked, 3, 1).code()).isEqualTo("ROOM_IN_MAINTENANCE");
    }

    @Test
    void extendingAndBookingTheSameNightsAtOnceCannotBothSucceed() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.sql("DELETE FROM reservations").update();
            long booked = book(room, 0, 1);
            checkIn(booked, 0);
            var replies = atOnce(List.of(
                    () -> extend(booked, 4, 1),
                    () -> post("/api/reservations", stay(room, 2, 5), admin)));
            assertThat(replies).filteredOn(r -> r.status() < 300).hasSize(1);
            assertThat(replies).filteredOn(r -> r.status() >= 300)
                    .allSatisfy(r -> assertThat(r.code()).isEqualTo("ROOM_NOT_AVAILABLE"));
        }
    }

    // ---------- permissions ----------

    @Test
    void viewersCannotRunTheFrontDeskButReceptionistsCan() throws Exception {
        long booked = book(room, 0, 2);
        String viewer = staff("viewer", Role.VIEWER);
        String path = "/api/reservations/" + booked;
        assertThat(post(path + "/check-in", Map.of("version", 0), viewer).status()).isEqualTo(403);
        assertThat(post(path + "/extend", Map.of("checkOut", today.plusDays(3).toString(), "version", 0), viewer)
                .status()).isEqualTo(403);
        assertThat(get(path + "/check-out", viewer).status()).isEqualTo(403);
        assertThat(post(path + "/check-out", Map.of("expectedTotalMinor", RATE, "expectedBalanceMinor", RATE, "version", 0), viewer).status())
                .isEqualTo(403);

        String reception = staff("reception", Role.RECEPTIONIST);
        assertThat(post(path + "/check-in", Map.of("version", 0), reception).status()).isEqualTo(200);
        assertThat(post(path + "/check-out", Map.of("expectedTotalMinor", RATE, "expectedBalanceMinor", RATE, "version", 1), reception).status())
                .isEqualTo(200);
        assertThat(jdbc.sql("SELECT action FROM audit_log WHERE entity_type = 'RESERVATION' ORDER BY id")
                .query(String.class).list()).containsExactly("RESERVATION_CREATED", "CHECKED_IN", "CHECKED_OUT");
    }

    // ---------- helpers ----------

    @FunctionalInterface
    private interface Call {
        Reply run() throws Exception;
    }

    private List<Reply> atOnce(List<Call> calls) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<Reply>> futures = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.run();
            })).toList();
            start.countDown();
            var replies = new ArrayList<Reply>();
            for (var future : futures) replies.add(future.get());
            return replies;
        }
    }

    private static long id(Reply reply) {
        assertThat(reply.status()).as(reply.raw()).isBetween(200, 201);
        return reply.body().path("id").asLong();
    }

    private long createRoom(String number) throws Exception {
        return id(post("/api/rooms", Map.of("roomNumber", number, "roomTypeId", type, "capacity", 2,
                "defaultPriceMinor", RATE, "currencyCode", "SAR"), admin));
    }

    private Map<String, Object> stay(long roomId, int from, int to) {
        return new HashMap<>(Map.of("guestId", guest, "roomId", roomId, "checkIn", today.plusDays(from).toString(),
                "checkOut", today.plusDays(to).toString(), "nightlyRateMinor", RATE, "currencyCode", "SAR"));
    }

    private long book(long roomId, int from, int to) throws Exception {
        return id(post("/api/reservations", stay(roomId, from, to), admin));
    }

    /** Moves a reservation in time, as if days had passed. */
    private void dates(long reservation, int from, int to) {
        jdbc.sql("UPDATE reservations SET check_in = ?, check_out = ?, total_minor = ? * nightly_rate_minor "
                        + "WHERE id = ?")
                .params(today.plusDays(from), today.plusDays(to), to - from, reservation)
                .update();
    }

    private Reply checkIn(long reservation, int version) throws Exception {
        return post("/api/reservations/" + reservation + "/check-in", Map.of("version", version), admin);
    }

    private Reply checkOut(long reservation, int version, long expected) throws Exception {
        return post("/api/reservations/" + reservation + "/check-out",
                Map.of("version", version, "expectedTotalMinor", expected, "expectedBalanceMinor", expected), admin);
    }

    private Reply extend(long reservation, int to, int version) throws Exception {
        return post("/api/reservations/" + reservation + "/extend",
                Map.of("checkOut", today.plusDays(to).toString(), "version", version), admin);
    }

    private tools.jackson.databind.JsonNode roomNow() throws Exception {
        return get("/api/rooms", admin).body().get(0);
    }

    private tools.jackson.databind.JsonNode overview() throws Exception {
        return get("/api/availability/overview", admin).body().path("rooms").get(0);
    }

    private void roomStatus(String status) throws Exception {
        int version = roomNow().path("version").asInt();
        assertThat(post("/api/rooms/" + room + "/status", Map.of("status", status, "version", version), admin)
                .status()).isEqualTo(200);
    }
}
