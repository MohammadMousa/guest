-- Two more roles: EMPLOYEE (adds charges to a guest's bill) and GUEST (books online for themself).
ALTER TABLE users DROP CHECK ck_users_role;
ALTER TABLE users
    ADD CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'RECEPTIONIST', 'EMPLOYEE', 'VIEWER', 'GUEST')),
    -- A GUEST account is tied to its guest profile; staff accounts have none.
    ADD COLUMN guest_id BIGINT NULL,
    ADD CONSTRAINT fk_users_guest FOREIGN KEY (guest_id) REFERENCES guests (id),
    ADD CONSTRAINT uq_users_guest UNIQUE (guest_id);

-- Bookings a guest makes online wait for the hotel's approval, unless they are paid in full first.
-- They stay RESERVED throughout, so they hold the room exactly like a booking made at the desk.
ALTER TABLE reservations
    ADD COLUMN source      VARCHAR(10)  NOT NULL DEFAULT 'DESK',
    ADD COLUMN approval    VARCHAR(10)  NULL,
    ADD COLUMN approved_at TIMESTAMP(6) NULL,
    ADD COLUMN approved_by BIGINT       NULL,
    ADD CONSTRAINT fk_res_approver FOREIGN KEY (approved_by) REFERENCES users (id),
    ADD CONSTRAINT ck_res_source CHECK (source IN ('DESK', 'ONLINE')),
    ADD CONSTRAINT ck_res_approval CHECK (approval IS NULL OR approval IN ('PENDING', 'APPROVED'));

-- Additions to a guest's bill during the stay: room service, laundry, minibar and so on.
-- A row is never changed except to void it once, with a reason; it is never deleted.
CREATE TABLE charges (
    id               BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    reservation_id   BIGINT       NOT NULL,
    category         VARCHAR(20)  NOT NULL,
    description      VARCHAR(200) NOT NULL,
    quantity         INT          NOT NULL,
    unit_price_minor BIGINT       NOT NULL,
    amount_minor     BIGINT       NOT NULL,
    -- The hotel's date of the charge.
    charge_date      DATE         NOT NULL,
    -- Sent by the app, so a repeated request does not add the charge twice.
    request_key      VARCHAR(64)  NULL,
    recorded_by      BIGINT       NOT NULL,
    recorded_at      TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    voided_at        TIMESTAMP(6) NULL,
    voided_by        BIGINT       NULL,
    void_reason      VARCHAR(500) NULL,
    CONSTRAINT fk_charge_reservation FOREIGN KEY (reservation_id) REFERENCES reservations (id),
    CONSTRAINT fk_charge_user FOREIGN KEY (recorded_by) REFERENCES users (id),
    CONSTRAINT fk_charge_voider FOREIGN KEY (voided_by) REFERENCES users (id),
    CONSTRAINT uq_charge_request UNIQUE (request_key),
    CONSTRAINT ck_charge_category CHECK (category IN
        ('ROOM_SERVICE', 'RESTAURANT', 'MINIBAR', 'LAUNDRY', 'SPA', 'TRANSPORT', 'OTHER')),
    CONSTRAINT ck_charge_quantity CHECK (quantity BETWEEN 1 AND 999),
    CONSTRAINT ck_charge_price CHECK (unit_price_minor > 0),
    CONSTRAINT ck_charge_amount CHECK (amount_minor = quantity * unit_price_minor),
    KEY idx_charge_reservation (reservation_id),
    KEY idx_charge_date (charge_date)
);
