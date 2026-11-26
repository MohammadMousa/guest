package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.Role;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReservationTest extends IntegrationTest {
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Riyadh"));
    private String admin;
    private long type;
    private long room101;
    private long room102;
    private long guest;

    @BeforeEach
    void hotel() throws Exception {
        admin = admin();
        type = id(post("/api/room-types", Map.of("nameEn", "Double"), admin));
        room101 = createRoom("101");
        room102 = createRoom("102");
        guest = id(post("/api/guests", Map.of("fullName", "Lina Haddad", "phone", "0501234567"), admin));
    }

    // ---------- booking and money ----------

    @Test
    void bookingStoresTheAgreedRateAndCalculatesTheTotal() throws Exception {
        var request = stay(room101, 1, 4);
        request.put("nightlyRateMinor", 19999);
        request.put("totalMinor", 1); // ignored: the server calculates
        var created = post("/api/reservations", request, admin);

        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("reservationNumber").asString()).matches("R-\\d{6}");
        assertThat(created.body().path("status").asString()).isEqualTo("RESERVED");
        assertThat(created.body().path("nights").asInt()).isEqualTo(3);
        assertThat(created.body().path("totalMinor").asLong()).isEqualTo(59997);
        assertThat(created.body().path("checkIn").asString()).isEqualTo(today.plusDays(1).toString());
        assertThat(created.body().path("checkOut").asString()).isEqualTo(today.plusDays(4).toString());
        assertThat(created.body().path("createdBy").asString()).isEqualTo("Administrator");
        assertThat(jdbc.sql("SELECT CAST(check_in AS CHAR) FROM reservations").query(String.class).single())
                .isEqualTo(today.plusDays(1).toString());

        // A new default price leaves the agreed rate alone.
        var change = new HashMap<>(room("101", 99999));
        change.put("active", true);
        change.put("version", 0);
        assertThat(put("/api/rooms/" + room101, change, admin).status()).isEqualTo(200);
        assertThat(get("/api/reservations/" + id(created), admin).body().path("nightlyRateMinor").asLong())
                .isEqualTo(19999);
    }

    @Test
    void badRequestsAreRefused() throws Exception {
        assertThat(book(room101, 3, 3).code()).isEqualTo("INVALID_DATES");
        assertThat(book(room101, 4, 3).code()).isEqualTo("INVALID_DATES");
        assertThat(book(room101, -1, 2).code()).isEqualTo("CHECK_IN_IN_PAST");
        assertThat(book(room101, 1, 367).code()).isEqualTo("STAY_TOO_LONG");
        assertThat(book(room101, 800, 801).code()).isEqualTo("TOO_FAR_AHEAD");
        assertThat(book(999_999, 1, 2).code()).isEqualTo("ROOM_UNAVAILABLE");

        var request = stay(room101, 1, 2);
        request.put("guestId", 999_999);
        assertThat(post("/api/reservations", request, admin).code()).isEqualTo("GUEST_NOT_FOUND");
        request = stay(room101, 1, 2);
        request.put("nightlyRateMinor", -1);
        assertThat(post("/api/reservations", request, admin).code()).isEqualTo("VALIDATION_FAILED");
        request = stay(room101, 1, 2);
        request.put("currencyCode", "USD");
        assertThat(post("/api/reservations", request, admin).code()).isEqualTo("CURRENCY_CHANGED");
        request = stay(room101, 1, 2);
        request.put("checkIn", "tomorrow");
        assertThat(post("/api/reservations", request, admin).status()).isEqualTo(400);
        assertThat(count()).isZero();
    }

    // ---------- overlap rules ----------

    @Test
    void overlapsAreRefusedButStaysMayMeetOnTheSameDay() throws Exception {
        assertThat(book(room101, 5, 10).status()).isEqualTo(201);

        int[][] overlapping = {{5, 10}, {4, 6}, {9, 11}, {6, 8}, {3, 12}};
        for (int[] days : overlapping) {
            assertThat(book(room101, days[0], days[1]).code()).as("%d-%d", days[0], days[1])
                    .isEqualTo("ROOM_NOT_AVAILABLE");
        }
        assertThat(book(room101, 3, 5).status()).isEqualTo(201);  // leaves the day the other arrives
        assertThat(book(room101, 10, 12).status()).isEqualTo(201); // arrives the day the other leaves
        assertThat(book(room102, 5, 10).status()).isEqualTo(201);
    }

    @Test
    void cancellingFreesTheRoomAndKeepsTheHistory() throws Exception {
        long first = id(book(room101, 1, 5));
        assertThat(bookableRooms(1, 5)).containsExactly("102");

        var cancelled = post("/api/reservations/" + first + "/cancel", Map.of("reason", "No-show", "version", 0), admin);
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.body().path("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelled.body().path("cancelReason").asString()).isEqualTo("No-show");
        assertThat(cancelled.body().path("cancelledBy").asString()).isEqualTo("Administrator");

        assertThat(bookableRooms(1, 5)).containsExactly("101", "102");
        assertThat(book(room101, 1, 5).status()).isEqualTo(201);
        assertThat(get("/api/reservations?guestId=" + guest, admin).body().path("total").asLong()).isEqualTo(2);

        // A cancelled booking can be neither edited nor cancelled again.
        assertThat(post("/api/reservations/" + first + "/cancel", Map.of("version", 1), admin).code())
                .isEqualTo("INVALID_STATUS_CHANGE");
        var edit = stay(room102, 20, 21);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + first, edit, admin).code()).isEqualTo("INVALID_STATUS_CHANGE");
    }

    @Test
    void maintenanceAndDeactivatedRoomsAreNotOffered() throws Exception {
        long booked = id(book(room101, 2, 4));
        roomStatus(room101, "MAINTENANCE", 0);

        assertThat(bookableRooms(10, 12)).containsExactly("102");
        assertThat(book(room101, 10, 12).code()).isEqualTo("ROOM_IN_MAINTENANCE");
        assertThat(get("/api/rooms/" + room101 + "/reservations", admin).body().size()).isEqualTo(1);

        // The notes can still change, but the dates cannot, and the booking can move to another room.
        var edit = stay(room101, 2, 4);
        edit.put("notes", "Guest told about the repair");
        edit.put("version", 0);
        assertThat(put("/api/reservations/" + booked, edit, admin).status()).isEqualTo(200);
        edit = stay(room101, 2, 5);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + booked, edit, admin).code()).isEqualTo("ROOM_IN_MAINTENANCE");
        edit = stay(room102, 2, 4);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + booked, edit, admin).status()).isEqualTo(200);

        var deactivate = new HashMap<>(room("102", 25000));
        deactivate.put("active", false);
        deactivate.put("version", 0);
        assertThat(put("/api/rooms/" + room102, deactivate, admin).status()).isEqualTo(200);
        assertThat(book(room102, 10, 12).code()).isEqualTo("ROOM_UNAVAILABLE");
        assertThat(bookableRooms(10, 12)).isEmpty();
    }

    @Test
    void dirtyRoomsCanStillBeBooked() throws Exception {
        roomStatus(room101, "DIRTY", 0);
        assertThat(book(room101, 1, 2).status()).isEqualTo(201);
    }

    // ---------- editing ----------

    @Test
    void editingChecksAvailabilityWithoutBlockingItself() throws Exception {
        long first = id(book(room101, 1, 5));
        book(room101, 8, 10);

        var edit = stay(room101, 2, 8);
        edit.put("version", 0);
        var saved = put("/api/reservations/" + first, edit, admin);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.body().path("totalMinor").asLong()).isEqualTo(6 * 25000);

        assertThat(put("/api/reservations/" + first, edit, admin).code()).isEqualTo("STALE_DATA");
        edit = stay(room101, 2, 9);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + first, edit, admin).code()).isEqualTo("ROOM_NOT_AVAILABLE");
        assertThat(get("/api/reservations/" + first, admin).body().path("checkOut").asString())
                .isEqualTo(today.plusDays(8).toString());
    }

    @Test
    void aLateArrivalCanBeExtendedButNotMovedIntoThePast() throws Exception {
        long booked = id(book(room101, 1, 5));
        jdbc.sql("UPDATE reservations SET check_in = ?, total_minor = DATEDIFF(check_out, ?) * nightly_rate_minor")
                .params(today.minusDays(2), today.minusDays(2)).update();

        var edit = stay(room101, -2, 6);
        edit.put("version", 0);
        assertThat(put("/api/reservations/" + booked, edit, admin).status()).isEqualTo(200);
        edit = stay(room101, -3, 6);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + booked, edit, admin).code()).isEqualTo("CHECK_IN_IN_PAST");
        edit = stay(room101, -2, 0);
        edit.put("version", 1);
        assertThat(put("/api/reservations/" + booked, edit, admin).code()).isEqualTo("CHECK_OUT_IN_PAST");
    }

    // ---------- concurrency ----------

    @Test
    void simultaneousRequestsCannotDoubleBookARoom() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.sql("DELETE FROM reservations").update();
            var requests = new ArrayList<Map<String, Object>>();
            // Different but overlapping ranges, all containing night 10.
            for (int i = 0; i < 12; i++) requests.add(stay(room101, 10 - i % 4, 11 + i % 3));

            var replies = atOnce(requests.stream()
                    .<Call>map(r -> () -> post("/api/reservations", r, admin)).toList());

            assertThat(replies).extracting(Reply::status).containsOnlyOnce(201);
            assertThat(replies).filteredOn(r -> r.status() != 201)
                    .allSatisfy(r -> assertThat(r.code()).isEqualTo("ROOM_NOT_AVAILABLE"));
            assertThat(count()).isEqualTo(1);
        }
    }

    @Test
    void twoBookingsCannotBeMovedIntoTheSameSlotAtOnce() throws Exception {
        long third = createRoom("103");
        for (int round = 0; round < 10; round++) {
            jdbc.sql("DELETE FROM reservations").update();
            long a = id(book(room101, 1, 3));
            long b = id(book(room102, 1, 3));
            var move = stay(third, 1, 3);
            move.put("version", 0);

            var replies = atOnce(List.of(
                    () -> put("/api/reservations/" + a, move, admin),
                    () -> put("/api/reservations/" + b, move, admin)));

            assertThat(replies).extracting(Reply::status).containsExactlyInAnyOrder(200, 409);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM reservations WHERE room_id = ?").param(third)
                    .query(Long.class).single()).isEqualTo(1);
        }
    }

    // ---------- availability ----------

    @Test
    void overviewShowsOccupancyAndConditionSeparately() throws Exception {
        long room103 = createRoom("103");
        long staying = id(book(room101, 0, 2));
        book(room102, 0, 1);
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN' WHERE id = ?").param(staying).update();
        roomStatus(room101, "MAINTENANCE", 0);
        roomStatus(room103, "DIRTY", 0);

        var overview = get("/api/availability/overview", admin).body();
        assertThat(overview.path("date").asString()).isEqualTo(today.toString());
        var summary = overview.path("summary");
        assertThat(List.of("total", "available", "reserved", "occupied", "maintenance", "dirty"))
                .extracting(k -> summary.path(k).asInt())
                .containsExactly(3, 1, 1, 1, 1, 1);
        var first = overview.path("rooms").get(0);
        assertThat(first.path("occupancy").asString()).isEqualTo("OCCUPIED");
        assertThat(first.path("room").path("status").asString()).isEqualTo("MAINTENANCE");

        // The day 102's guest leaves, the room is free again.
        var tomorrow = get("/api/availability/overview?date=" + today.plusDays(1), admin).body();
        assertThat(tomorrow.path("rooms").get(1).path("occupancy").asString()).isEqualTo("VACANT");
        assertThat(get("/api/availability/overview?status=DIRTY", admin).body().path("rooms").size()).isEqualTo(1);
    }

    @Test
    void anOverstayingGuestKeepsTheRoomThroughToday() throws Exception {
        long booked = id(book(room101, 0, 1));
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN', check_in = ?, check_out = ?, "
                        + "total_minor = 2 * nightly_rate_minor")
                .params(today.minusDays(3), today.minusDays(1)).update();

        assertThat(book(room101, 0, 2).code()).isEqualTo("ROOM_NOT_AVAILABLE");
        assertThat(bookableRooms(0, 2)).containsExactly("102");
        var night = get("/api/availability/overview", admin).body().path("rooms").get(0);
        assertThat(night.path("occupancy").asString()).isEqualTo("OCCUPIED");
        assertThat(night.path("booking").path("overdue").asBoolean()).isTrue();
        assertThat(book(room101, 1, 3).status()).isEqualTo(201); // from tomorrow
        assertThat(booked).isPositive();
    }

    @Test
    void aGuestDueOutTodayDoesNotBlockTonightsArrival() throws Exception {
        book(room101, 0, 1);
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN', check_in = ?, check_out = ?")
                .params(today.minusDays(1), today).update();
        assertThat(book(room101, 0, 2).status()).isEqualTo(201);
    }

    @Test
    void aGuestDueOutTodayStillOccupiesTheRoomUntilCheckedOut() throws Exception {
        book(room101, 0, 1);
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN', check_in = ?, check_out = ?")
                .params(today.minusDays(1), today).update();

        var now = get("/api/availability/overview", admin).body();
        var room = now.path("rooms").get(0);
        assertThat(room.path("occupancy").asString()).isEqualTo("OCCUPIED");
        assertThat(room.path("available").asBoolean()).isFalse();
        assertThat(now.path("summary").path("occupied").asInt()).isEqualTo(1);
        assertThat(now.path("summary").path("available").asInt()).isEqualTo(1); // only the other room
        // It can still be booked for tonight, and tomorrow's picture is unaffected.
        assertThat(bookableRooms(0, 1)).containsExactly("101", "102");
        var tomorrow = get("/api/availability/overview?date=" + today.plusDays(1), admin).body();
        assertThat(tomorrow.path("rooms").get(0).path("occupancy").asString()).isEqualTo("VACANT");
    }

    @Test
    void finishedStaysDoNotBlock() throws Exception {
        book(room101, 0, 5);
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_OUT'").update();
        assertThat(book(room101, 0, 5).status()).isEqualTo(201);
    }

    // ---------- permissions, search, other rules ----------

    @Test
    void viewersSeeAvailabilityWithoutGuestsAndCannotBook() throws Exception {
        long booked = id(book(room101, 0, 2));
        String viewer = staff("viewer", Role.VIEWER);

        var overview = get("/api/availability/overview", viewer);
        assertThat(overview.status()).isEqualTo(200);
        assertThat(overview.raw()).doesNotContain("Lina", "R-0", "\"reservationId\":" + booked);
        assertThat(get("/api/availability?checkIn=" + today + "&checkOut=" + today.plusDays(1), viewer).status())
                .isEqualTo(200);
        assertThat(get("/api/reservations", viewer).status()).isEqualTo(403);
        assertThat(get("/api/reservations/" + booked, viewer).status()).isEqualTo(403);
        assertThat(get("/api/rooms/" + room101 + "/reservations", viewer).status()).isEqualTo(403);
        assertThat(post("/api/reservations", stay(room102, 1, 2), viewer).status()).isEqualTo(403);
        assertThat(post("/api/reservations/" + booked + "/cancel", Map.of("version", 0), viewer).status())
                .isEqualTo(403);

        String reception = staff("reception", Role.RECEPTIONIST);
        assertThat(post("/api/reservations", stay(room102, 1, 2), reception).status()).isEqualTo(201);
        assertThat(get("/api/availability/overview", reception).raw()).contains("Lina Haddad");
    }

    @Test
    void reservationsAreSearchedAndFiltered() throws Exception {
        String number = book(room101, 1, 3).body().path("reservationNumber").asString();
        long second = id(book(room102, 10, 12));
        post("/api/reservations/" + second + "/cancel", Map.of("version", 0), admin);

        assertThat(total("q=" + number)).isEqualTo(1);
        assertThat(total("q=lina")).isEqualTo(2);
        assertThat(total("q=050123")).isEqualTo(2);
        assertThat(total("status=CANCELLED")).isEqualTo(1);
        assertThat(total("roomId=" + room101)).isEqualTo(1);
        assertThat(total("from=" + today.plusDays(3) + "&to=" + today.plusDays(10))).isZero();
        assertThat(total("from=" + today.plusDays(2) + "&to=" + today.plusDays(11))).isEqualTo(2);
    }

    @Test
    void theCurrencyLocksOnceThereIsAReservation() throws Exception {
        long booked = id(book(room101, 1, 2));
        post("/api/reservations/" + booked + "/cancel", Map.of("version", 0), admin);
        var change = Map.of("hotelNameEn", "My Hotel", "currencyCode", "USD", "timeZone", "Asia/Riyadh", "version", 0);
        assertThat(put("/api/settings", change, admin).code()).isEqualTo("CURRENCY_LOCKED");
    }

    @Test
    void anOccupiedRoomCannotBeDeactivated() throws Exception {
        book(room101, 0, 2);
        jdbc.sql("UPDATE reservations SET status = 'CHECKED_IN'").update();
        var deactivate = new HashMap<>(room("101", 25000));
        deactivate.put("active", false);
        deactivate.put("version", 0);
        assertThat(put("/api/rooms/" + room101, deactivate, admin).code()).isEqualTo("ROOM_OCCUPIED");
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

    private Map<String, Object> room(String number, int price) {
        return Map.of("roomNumber", number, "roomTypeId", type, "capacity", 2,
                "defaultPriceMinor", price, "currencyCode", "SAR");
    }

    private long createRoom(String number) throws Exception {
        return id(post("/api/rooms", room(number, 25000), admin));
    }

    private void roomStatus(long room, String status, int version) throws Exception {
        assertThat(post("/api/rooms/" + room + "/status", Map.of("status", status, "version", version), admin)
                .status()).isEqualTo(200);
    }

    /** A stay given as days from today. */
    private Map<String, Object> stay(long room, int from, int to) {
        return new HashMap<>(Map.of("guestId", guest, "roomId", room, "checkIn", today.plusDays(from).toString(),
                "checkOut", today.plusDays(to).toString(), "nightlyRateMinor", 25000, "currencyCode", "SAR"));
    }

    private Reply book(long room, int from, int to) throws Exception {
        return post("/api/reservations", stay(room, from, to), admin);
    }

    private List<String> bookableRooms(int from, int to) throws Exception {
        var reply = get("/api/availability?checkIn=" + today.plusDays(from) + "&checkOut=" + today.plusDays(to), admin);
        assertThat(reply.status()).isEqualTo(200);
        var numbers = new ArrayList<String>();
        reply.body().forEach(room -> numbers.add(room.path("roomNumber").asString()));
        return numbers;
    }

    private long count() {
        return jdbc.sql("SELECT COUNT(*) FROM reservations").query(Long.class).single();
    }

    private long total(String query) throws Exception {
        return get("/api/reservations?" + query, admin).body().path("total").asLong();
    }
}
