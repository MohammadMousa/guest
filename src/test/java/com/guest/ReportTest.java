package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import com.guest.auth.Role;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Dashboard counts and financial reports, checked against records created through the API. */
class ReportTest extends IntegrationTest {
    private static final ZoneId HOTEL = ZoneId.of("Asia/Riyadh");
    private static final long RATE = 10000;
    private final LocalDate today = LocalDate.now(HOTEL);
    private String admin;
    private long type;
    private long guest;
    private int rooms;

    @BeforeEach
    void hotel() throws Exception {
        admin = admin();
        rooms = 0;
        type = id(post("/api/room-types", Map.of("nameEn", "Double"), admin));
        guest = id(post("/api/guests", Map.of("fullName", "Lina Haddad", "phone", "0501234567"), admin));
    }

    // ---------- money ----------

    @Test
    void bookingsAreNeitherRevenueNorMoneyReceived() throws Exception {
        book(room(), 0, 3);
        long staying = book(room(), 0, 2);
        checkIn(staying);

        var report = report("");
        assertThat(report.path("revenue").path("totalMinor").asLong()).isZero();
        assertThat(report.path("payments").path("receivedMinor").asLong()).isZero();
        assertThat(balance(report, "inHouse")).containsExactly(1L, 2 * RATE);
        assertThat(balance(report, "upcoming")).containsExactly(1L, 3 * RATE);
        assertThat(balance(report, "checkedOut")).containsExactly(0L, 0L);
    }

    @Test
    void revenueAndPaymentsAreCountedSeparately() throws Exception {
        long stayed = book(room(), 0, 3);
        checkIn(stayed);
        checkOut(stayed, RATE, RATE);                  // leaves the same day: 1 night, unpaid
        long advance = book(room(), 5, 9);
        pay(advance, 25000, "CASH", 0);                // money in, nothing earned yet

        var report = report("");
        assertThat(report.path("revenue").path("totalMinor").asLong()).isEqualTo(RATE);
        assertThat(report.path("revenue").path("stays").asInt()).isEqualTo(1);
        assertThat(report.path("revenue").path("nights").asInt()).isEqualTo(1);
        assertThat(report.path("payments").path("receivedMinor").asLong()).isEqualTo(25000);
        assertThat(balance(report, "checkedOut")).containsExactly(1L, RATE);
        assertThat(balance(report, "upcoming")).containsExactly(1L, 15000L);
        var day = report.path("days").get(0);
        assertThat(day.path("revenueMinor").asLong()).isEqualTo(RATE);
        assertThat(day.path("netPaymentsMinor").asLong()).isEqualTo(25000);
    }

    @Test
    void refundsAndReversalsAreShownApartAndByMethod() throws Exception {
        long booked = book(room(), 1, 11);
        long cash = pay(booked, 30000, "CASH", 0);
        long mistake = pay(booked, 5000, "CARD", 0);
        post("/api/payments/" + mistake + "/reverse", Map.of("reason", "x"), admin);
        post("/api/payments/" + cash + "/refund", Map.of("amountMinor", 8000, "currencyCode", "SAR", "method", "CASH",
                "reason", "x", "requestKey", UUID.randomUUID().toString()), admin);

        var payments = report("").path("payments");
        assertThat(List.of("receivedMinor", "refundedMinor", "reversedMinor", "netMinor"))
                .extracting(k -> payments.path(k).asLong())
                .containsExactly(35000L, 8000L, 5000L, 22000L);
        assertThat(payments.path("byMethod").size()).isEqualTo(2);
        var card = payments.path("byMethod").get(0);
        assertThat(card.path("method").asString()).isEqualTo("CARD");
        assertThat(card.path("netMinor").asLong()).isZero();
        assertThat(payments.path("byMethod").get(1).path("netMinor").asLong()).isEqualTo(22000);
    }

    @Test
    void balancesAreNeverNettedAgainstEachOther() throws Exception {
        long owes = book(room(), 0, 1);
        checkIn(owes);
        checkOut(owes, RATE, RATE);
        long cancelled = book(room(), 2, 4);
        pay(cancelled, 7000, "CASH", 0);
        post("/api/reservations/" + cancelled + "/cancel", Map.of("version", 0), admin);
        long settled = book(room(), 2, 3);
        pay(settled, RATE, "CASH", 0);

        var report = report("");
        assertThat(balance(report, "checkedOut")).containsExactly(1L, RATE);
        assertThat(balance(report, "refundsDue")).containsExactly(1L, 7000L);
        assertThat(balance(report, "upcoming")).containsExactly(0L, 0L);
        var rows = get("/api/reports/balances", admin).body();
        assertThat(rows.size()).isEqualTo(2);
        assertThat(rows.toString()).contains("\"balanceMinor\":-7000", "\"balanceMinor\":10000");
    }

    @Test
    void dateFiltersUseTheHotelsDayNotUtc() throws Exception {
        long stay = book(room(), 0, 1);
        checkIn(stay);
        checkOut(stay, RATE, RATE);
        long advance = book(room(), 3, 5);
        pay(advance, 4000, "CASH", 40);

        // 00:30 on 1 March at the hotel is still 28 February in UTC.
        LocalDate march = LocalDate.of(2026, 3, 1);
        jdbc.sql("UPDATE reservations SET checked_out_at = ? WHERE id = ?")
                .params(Timestamp.from(march.atTime(LocalTime.of(0, 30)).atZone(HOTEL).toInstant()), stay).update();
        assertThat(revenue("from=2026-03-01&to=2026-03-01")).isEqualTo(RATE);
        assertThat(revenue("from=2026-02-28&to=2026-02-28")).isZero();
        jdbc.sql("UPDATE reservations SET checked_out_at = ? WHERE id = ?")
                .params(Timestamp.from(march.atTime(LocalTime.of(23, 59)).atZone(HOTEL).toInstant()), stay).update();
        assertThat(revenue("from=2026-03-01&to=2026-03-01")).isEqualTo(RATE);
        assertThat(revenue("from=2026-03-02&to=2026-03-02")).isZero();
        var stays = get("/api/reports/completed-stays?from=2026-03-01&to=2026-03-01", admin).body();
        assertThat(stays.size()).isEqualTo(1);
        assertThat(stays.get(0).path("checkedOutLocal").asString()).isEqualTo("2026-03-01 23:59");

        LocalDate paid = today.minusDays(40);
        assertThat(report("from=" + paid + "&to=" + paid).path("payments").path("receivedMinor").asLong())
                .isEqualTo(4000);
        assertThat(report("from=" + paid.plusDays(1) + "&to=" + today).path("payments").path("receivedMinor").asLong())
                .isZero();
    }

    @Test
    void withoutDatesTheReportCoversThisMonthAndBadRangesAreRefused() throws Exception {
        var report = report("");
        assertThat(report.path("from").asString()).isEqualTo(today.withDayOfMonth(1).toString());
        assertThat(report.path("to").asString()).isEqualTo(today.toString());
        for (String bad : List.of("from=2026-02-02&to=2026-02-01", "from=2025-01-01&to=2026-01-02",
                "from=%2B999999999-01-01&to=%2B999999999-01-02")) {
            assertThat(get("/api/reports/financial?" + bad, admin).status()).as(bad).isEqualTo(400);
        }
        assertThat(get("/api/reports/financial?from=2025-01-01&to=2026-01-01", admin).status()).isEqualTo(200);
    }

    // ---------- dashboard ----------

    @Test
    void theDashboardCountsMatchTheRecords() throws Exception {
        // Arrivals today: one waiting, one already in, one cancelled (not counted).
        book(room(), 0, 2);
        long arrived = book(room(), 0, 3);
        checkIn(arrived);
        long cancelled = book(room(), 0, 1);
        post("/api/reservations/" + cancelled + "/cancel", Map.of("version", 0), admin);
        // Departures: one still to leave today, one that left early today.
        long dueOut = book(room(), 0, 1);
        checkIn(dueOut);
        dates(dueOut, -2, 0);
        long left = book(room(), 0, 4);
        checkIn(left);
        checkOut(left, RATE, RATE);
        // Overdue: a guest who should have left, and one who never arrived.
        long overstay = book(room(), 0, 1);
        checkIn(overstay);
        dates(overstay, -3, -1);
        long noShow = book(room(), 0, 5);
        dates(noShow, -1, 4);
        // Upcoming, and a room under maintenance.
        book(room(), 3, 4);
        long broken = room();
        post("/api/rooms/" + broken + "/status", Map.of("status", "MAINTENANCE", "version", 0), admin);

        var board = get("/api/dashboard", admin).body();
        assertThat(board.path("today").asString()).isEqualTo(today.toString());
        var counts = board.path("counts");
        assertThat(movement(counts, "arrivals")).containsExactly(3L, 2L, 1L); // includes the early leaver's arrival
        assertThat(movement(counts, "departures")).containsExactly(2L, 1L, 1L);
        assertThat(counts.path("overdueArrivals").asInt()).isEqualTo(1);
        assertThat(counts.path("overdueStays").asInt()).isEqualTo(1);
        assertThat(counts.path("activeReservations").asInt()).isEqualTo(6);
        assertThat(counts.path("upcomingReservations").asInt()).isEqualTo(1);

        var summary = board.path("rooms");
        assertThat(summary.path("total").asInt()).isEqualTo(9);
        assertThat(summary.path("occupied").asInt()).isEqualTo(3);
        assertThat(summary.path("maintenance").asInt()).isEqualTo(1);
        assertThat(summary.path("dirty").asInt()).isEqualTo(1);
        // Free: the cancelled room, the early leaver's (dirty), and the one booked later.
        assertThat(summary.path("available").asInt()).isEqualTo(3);
        assertThat(summary.path("readyNow").asInt()).isEqualTo(2);

        var overview = get("/api/availability/overview", admin).body().path("summary");
        assertThat(overview.path("available").asInt()).isEqualTo(summary.path("available").asInt());
        assertThat(overview.path("occupied").asInt()).isEqualTo(summary.path("occupied").asInt());
        assertThat(board.path("lists").path("recent").size()).isEqualTo(5);
        assertThat(board.path("lists").path("upcoming").size()).isEqualTo(1);
        assertThat(board.toString()).doesNotContain("Minor");
    }

    @Test
    void anEmptyHotelShowsZeros() throws Exception {
        var board = get("/api/dashboard", admin).body();
        assertThat(board.path("rooms").path("total").asInt()).isZero();
        assertThat(movement(board.path("counts"), "arrivals")).containsExactly(0L, 0L, 0L);
        assertThat(report("").path("days").size()).isZero();
    }

    @Test
    void theGreetingTimeIsTheHotelsNotTheServers() throws Exception {
        // Two zones 25 hours apart, so neither can pass by matching the server's own clock.
        for (String name : List.of("Pacific/Kiritimati", "Pacific/Pago_Pago")) {
            jdbc.sql("UPDATE hotel_settings SET time_zone = ?").param(name).update();
            var format = DateTimeFormatter.ofPattern("HH:mm");
            var before = LocalTime.now(ZoneId.of(name)).format(format);
            var shown = get("/api/dashboard", admin).body().path("hotelTime").asString();
            var after = LocalTime.now(ZoneId.of(name)).format(format);
            assertThat(shown).as(name).isIn(before, after);
        }
    }

    @Test
    void listedBookingsSayHowManyWholeMinutesAgoTheyWereMade() throws Exception {
        long older = book(room(), 0, 2);
        long ahead = book(room(), 3, 4);
        madeMinutesAgo(older, "90 * 60 + 30");   // 90.5 minutes: only whole minutes count
        madeMinutesAgo(ahead, "-300");           // a stored time in the future never goes negative

        var lists = get("/api/dashboard", admin).body().path("lists");
        assertThat(lists.path("arrivals").get(0).path("createdMinutesAgo").isIntegralNumber()).isTrue();
        assertThat(lists.path("arrivals").get(0).path("createdMinutesAgo").asLong()).isEqualTo(90);
        assertThat(lists.path("upcoming").get(0).path("createdMinutesAgo").asLong()).isZero();
        assertThat(lists.path("recent").get(1).path("createdMinutesAgo").asLong()).isEqualTo(90);
    }

    // ---------- permissions ----------

    @Test
    void eachRoleSeesOnlyWhatItMay() throws Exception {
        book(room(), 0, 2);
        String reception = staff("reception", Role.RECEPTIONIST);
        String viewer = staff("viewer", Role.VIEWER);

        var forViewer = get("/api/dashboard", viewer);
        assertThat(forViewer.status()).isEqualTo(200);
        assertThat(forViewer.raw()).doesNotContain("Lina", "R-0", "Minor");
        assertThat(forViewer.body().path("lists").isNull()).isTrue();
        assertThat(forViewer.body().path("paymentLinksToReview").isNull()).isTrue();
        assertThat(forViewer.body().path("counts").path("arrivals").path("expected").asInt()).isEqualTo(1);
        assertThat(get("/api/dashboard", reception).raw()).contains("Lina Haddad", "\"paymentLinksToReview\":0");

        for (String path : List.of("/api/reports/financial", "/api/reports/completed-stays", "/api/reports/balances")) {
            assertThat(get(path, reception).status()).as(path).isEqualTo(403);
            assertThat(get(path, viewer).status()).as(path).isEqualTo(403);
            assertThat(get(path, null).status()).as(path).isEqualTo(401);
        }
    }

    // ---------- helpers ----------

    private static long id(Reply reply) {
        assertThat(reply.status()).as(reply.raw()).isBetween(200, 201);
        return reply.body().path("id").asLong();
    }

    private long room() throws Exception {
        return id(post("/api/rooms", Map.of("roomNumber", String.valueOf(101 + rooms++), "roomTypeId", type,
                "capacity", 2, "defaultPriceMinor", RATE, "currencyCode", "SAR"), admin));
    }

    private long book(long room, int from, int to) throws Exception {
        return id(post("/api/reservations", Map.of("guestId", guest, "roomId", room,
                "checkIn", today.plusDays(from).toString(), "checkOut", today.plusDays(to).toString(),
                "nightlyRateMinor", RATE, "currencyCode", "SAR"), admin));
    }

    private void dates(long reservation, int from, int to) {
        jdbc.sql("UPDATE reservations SET check_in = ?, check_out = ?, total_minor = ? * nightly_rate_minor "
                        + "WHERE id = ?")
                .params(today.plusDays(from), today.plusDays(to), to - from, reservation).update();
    }

    private void madeMinutesAgo(long reservation, String seconds) {
        jdbc.sql("UPDATE reservations SET created_at = CURRENT_TIMESTAMP(6) - INTERVAL (" + seconds
                + ") SECOND WHERE id = ?").param(reservation).update();
    }

    private void checkIn(long reservation) throws Exception {
        assertThat(post("/api/reservations/" + reservation + "/check-in", Map.of("version", 0), admin).status())
                .isEqualTo(200);
    }

    private void checkOut(long reservation, long total, long balance) throws Exception {
        assertThat(post("/api/reservations/" + reservation + "/check-out",
                Map.of("version", 1, "expectedTotalMinor", total, "expectedBalanceMinor", balance), admin).status())
                .isEqualTo(200);
    }

    private long pay(long reservation, long amount, String method, int daysAgo) throws Exception {
        return id(post("/api/reservations/" + reservation + "/payments", Map.of("amountMinor", amount,
                "currencyCode", "SAR", "method", method, "paymentDate", today.minusDays(daysAgo).toString(),
                "requestKey", UUID.randomUUID().toString()), admin));
    }

    private JsonNode report(String query) throws Exception {
        var reply = get("/api/reports/financial?" + query, admin);
        assertThat(reply.status()).as(reply.raw()).isEqualTo(200);
        return reply.body();
    }

    private long revenue(String query) throws Exception {
        return report(query).path("revenue").path("totalMinor").asLong();
    }

    private static List<Long> balance(JsonNode report, String bucket) {
        var b = report.path("balances").path(bucket);
        return List.of(b.path("reservations").asLong(), b.path("amountMinor").asLong());
    }

    private static List<Long> movement(JsonNode counts, String name) {
        var m = counts.path(name);
        return List.of(m.path("expected").asLong(), m.path("done").asLong(), m.path("pending").asLong());
    }
}
