package com.guest.reservation;

/**
 * The one definition of which reservations take up a room.
 * <ul>
 * <li>Only RESERVED and CHECKED_IN count; cancelled and finished stays never block.</li>
 * <li>A stay is [check_in, check_out), so two stays may meet on the same day.</li>
 * <li>A guest still checked in after the check-out date keeps the room through today.</li>
 * </ul>
 */
final class Occupancy {
    private Occupancy() {}

    /** SQL: the day after the last night that reservation {@code r} takes up. Needs :today. */
    static final String END = "(CASE WHEN r.status = 'CHECKED_IN' AND r.check_out < :today "
            + "THEN DATE_ADD(:today, INTERVAL 1 DAY) ELSE r.check_out END)";

    /** SQL: reservation {@code r} takes up a night in [:from, :to). Needs :today. */
    static final String OVERLAPS = "r.status IN ('RESERVED', 'CHECKED_IN') "
            + "AND r.check_in < :to AND " + END + " > :from";
}
