ALTER TABLE reservations
    ADD COLUMN checked_in_at     TIMESTAMP(6) NULL,
    ADD COLUMN checked_in_by     BIGINT       NULL,
    ADD COLUMN checked_out_at    TIMESTAMP(6) NULL,
    ADD COLUMN checked_out_by    BIGINT       NULL,
    -- Fixed at check-out. The booked dates and total stay as they were agreed.
    ADD COLUMN charged_nights    INT          NULL,
    ADD COLUMN final_total_minor BIGINT       NULL,
    ADD CONSTRAINT fk_res_checked_in_by FOREIGN KEY (checked_in_by) REFERENCES users (id),
    ADD CONSTRAINT fk_res_checked_out_by FOREIGN KEY (checked_out_by) REFERENCES users (id),
    ADD CONSTRAINT ck_res_final CHECK (
        (charged_nights IS NULL AND final_total_minor IS NULL)
        OR (charged_nights >= 1 AND final_total_minor = charged_nights * nightly_rate_minor));

-- The database itself refuses two checked-in guests in one room. The column is NULL for every
-- other status, and a unique index allows any number of NULLs.
ALTER TABLE reservations
    ADD COLUMN occupied_room_id BIGINT
        GENERATED ALWAYS AS (CASE WHEN status = 'CHECKED_IN' THEN room_id END) VIRTUAL,
    ADD CONSTRAINT uq_res_one_guest_per_room UNIQUE (occupied_room_id);
