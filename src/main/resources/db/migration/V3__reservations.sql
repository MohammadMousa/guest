CREATE TABLE reservations (
    id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    -- Set in the same transaction as the insert, from the id.
    reservation_number VARCHAR(20)   NULL,
    guest_id           BIGINT        NOT NULL,
    room_id            BIGINT        NOT NULL,
    -- The stay is [check_in, check_out): the check-out day is free for the next guest.
    check_in           DATE          NOT NULL,
    check_out          DATE          NOT NULL,
    -- Agreed when booking; a later change of the room's default price does not touch it.
    nightly_rate_minor BIGINT        NOT NULL,
    total_minor        BIGINT        NOT NULL,
    status             VARCHAR(20)   NOT NULL DEFAULT 'RESERVED',
    notes              VARCHAR(1000) NULL,
    cancel_reason      VARCHAR(500)  NULL,
    cancelled_at       TIMESTAMP(6)  NULL,
    cancelled_by       BIGINT        NULL,
    created_by         BIGINT        NOT NULL,
    created_at         TIMESTAMP(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at         TIMESTAMP(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    version            INT           NOT NULL DEFAULT 0,
    CONSTRAINT uq_reservations_number UNIQUE (reservation_number),
    CONSTRAINT fk_res_guest FOREIGN KEY (guest_id) REFERENCES guests (id),
    CONSTRAINT fk_res_room FOREIGN KEY (room_id) REFERENCES rooms (id),
    CONSTRAINT fk_res_creator FOREIGN KEY (created_by) REFERENCES users (id),
    CONSTRAINT fk_res_canceller FOREIGN KEY (cancelled_by) REFERENCES users (id),
    CONSTRAINT ck_res_dates CHECK (check_out > check_in),
    CONSTRAINT ck_res_rate CHECK (nightly_rate_minor >= 0),
    CONSTRAINT ck_res_total CHECK (total_minor = DATEDIFF(check_out, check_in) * nightly_rate_minor),
    CONSTRAINT ck_res_status CHECK (status IN ('RESERVED', 'CHECKED_IN', 'CHECKED_OUT', 'CANCELLED')),
    KEY idx_res_room (room_id, status, check_in, check_out),
    KEY idx_res_guest (guest_id, check_in),
    KEY idx_res_dates (check_in, check_out)
);
