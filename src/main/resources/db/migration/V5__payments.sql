-- Money that actually moved. Rows are only ever added: a mistake is corrected by another row.
CREATE TABLE payments (
    id                BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    reservation_id    BIGINT       NOT NULL,
    -- PAYMENT: money received. REVERSAL: the record was a mistake. REFUND: money given back.
    type              VARCHAR(10)  NOT NULL,
    -- Positive for a payment, negative for a reversal or refund, so the paid amount is SUM(amount_minor).
    amount_minor      BIGINT       NOT NULL,
    method            VARCHAR(20)  NOT NULL,
    source            VARCHAR(12)  NOT NULL DEFAULT 'MANUAL',
    -- The hotel's date the money moved.
    payment_date      DATE         NOT NULL,
    reference         VARCHAR(100) NULL,
    notes             VARCHAR(500) NULL,
    corrects_id       BIGINT       NULL,
    -- Online payments only; unique, so one gateway payment can never be counted twice.
    gateway_reference VARCHAR(200) NULL,
    -- Sent by the dashboard, so a repeated request does not record the money again.
    request_key       VARCHAR(64)  NULL,
    recorded_by       BIGINT       NOT NULL,
    recorded_at       TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_pay_reservation FOREIGN KEY (reservation_id) REFERENCES reservations (id),
    CONSTRAINT fk_pay_corrects FOREIGN KEY (corrects_id) REFERENCES payments (id),
    CONSTRAINT fk_pay_user FOREIGN KEY (recorded_by) REFERENCES users (id),
    CONSTRAINT uq_pay_gateway UNIQUE (source, gateway_reference),
    CONSTRAINT uq_pay_request UNIQUE (request_key),
    CONSTRAINT ck_pay_type CHECK (type IN ('PAYMENT', 'REVERSAL', 'REFUND')),
    CONSTRAINT ck_pay_method CHECK (method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'OTHER')),
    CONSTRAINT ck_pay_source CHECK (source IN ('MANUAL', 'STRIPE', 'MYFATOORAH')),
    CONSTRAINT ck_pay_sign CHECK ((type = 'PAYMENT' AND amount_minor > 0) OR (type <> 'PAYMENT' AND amount_minor < 0)),
    KEY idx_pay_reservation (reservation_id),
    KEY idx_pay_date (payment_date)
);
-- MySQL does not allow a CHECK on a column used by a foreign key's action, so "a correction names the
-- payment it corrects" is enforced by PaymentService.

-- Online payment links. Nothing here counts as money until a row appears in payments.
CREATE TABLE payment_links (
    id                BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    reservation_id    BIGINT        NOT NULL,
    provider          VARCHAR(12)   NOT NULL,
    amount_minor      BIGINT        NOT NULL,
    currency_code     CHAR(3)       NOT NULL,
    status            VARCHAR(14)   NOT NULL,
    -- What we told the gateway this payment is for; it must come back with the same value.
    merchant_reference VARCHAR(64)  NOT NULL,
    gateway_reference VARCHAR(200)  NULL,
    url               VARCHAR(2000) NULL,
    detail            VARCHAR(300)  NULL,
    created_by        BIGINT        NOT NULL,
    created_at        TIMESTAMP(6)  NOT NULL,
    expires_at        TIMESTAMP(6)  NOT NULL,
    next_check_at     TIMESTAMP(6)  NOT NULL,
    -- A cancelled or expired link that can still be paid is checked until this time.
    watch_until       TIMESTAMP(6)  NULL,
    -- At most one open link per reservation.
    open_reservation_id BIGINT GENERATED ALWAYS AS
        (CASE WHEN status IN ('CREATING', 'PENDING') THEN reservation_id END) VIRTUAL,
    CONSTRAINT fk_link_reservation FOREIGN KEY (reservation_id) REFERENCES reservations (id),
    CONSTRAINT fk_link_user FOREIGN KEY (created_by) REFERENCES users (id),
    CONSTRAINT uq_link_open UNIQUE (open_reservation_id),
    CONSTRAINT uq_link_gateway UNIQUE (provider, gateway_reference),
    CONSTRAINT ck_link_provider CHECK (provider IN ('STRIPE', 'MYFATOORAH')),
    CONSTRAINT ck_link_status CHECK (status IN
        ('CREATING', 'PENDING', 'PAID', 'FAILED', 'EXPIRED', 'CANCELLED', 'NEEDS_REVIEW')),
    CONSTRAINT ck_link_amount CHECK (amount_minor > 0),
    KEY idx_link_due (next_check_at, status),
    KEY idx_link_reservation (reservation_id)
);

ALTER TABLE hotel_settings
    ADD COLUMN stripe_enabled     BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN myfatoorah_enabled BOOLEAN NOT NULL DEFAULT FALSE;
