-- One row: this release manages a single hotel.
CREATE TABLE hotel_settings (
    id            TINYINT      NOT NULL PRIMARY KEY,
    hotel_name_en VARCHAR(150) NOT NULL,
    hotel_name_ar VARCHAR(150) NULL,
    currency_code CHAR(3)      NOT NULL,
    time_zone     VARCHAR(60)  NOT NULL,
    version       INT          NOT NULL DEFAULT 0,
    updated_at    TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT ck_settings_single CHECK (id = 1)
);
INSERT INTO hotel_settings (id, hotel_name_en, currency_code, time_zone) VALUES (1, 'My Hotel', 'SAR', 'Asia/Riyadh');

CREATE TABLE room_types (
    id      BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name_en VARCHAR(80)  NOT NULL,
    name_ar VARCHAR(80)  NULL,
    active  BOOLEAN      NOT NULL DEFAULT TRUE,
    version INT          NOT NULL DEFAULT 0,
    CONSTRAINT uq_room_types_name UNIQUE (name_en)
);

CREATE TABLE rooms (
    id                  BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_number         VARCHAR(20)  NOT NULL,
    room_type_id        BIGINT       NOT NULL,
    capacity            INT          NOT NULL,
    -- Money is stored in the currency's smallest unit.
    default_price_minor BIGINT       NOT NULL,
    status              VARCHAR(20)  NOT NULL DEFAULT 'CLEAN',
    description         VARCHAR(500) NULL,
    active              BOOLEAN      NOT NULL DEFAULT TRUE,
    version             INT          NOT NULL DEFAULT 0,
    created_at          TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT uq_rooms_number UNIQUE (room_number),
    CONSTRAINT fk_rooms_type FOREIGN KEY (room_type_id) REFERENCES room_types (id),
    CONSTRAINT ck_rooms_status CHECK (status IN ('CLEAN', 'DIRTY', 'MAINTENANCE')),
    CONSTRAINT ck_rooms_capacity CHECK (capacity BETWEEN 1 AND 50),
    CONSTRAINT ck_rooms_price CHECK (default_price_minor >= 0)
);

CREATE TABLE guests (
    id                    BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    full_name             VARCHAR(150)  NOT NULL,
    phone                 VARCHAR(30)   NOT NULL,
    -- Digits only, for searching. Not unique: family members may share a number.
    phone_digits          VARCHAR(30)   NOT NULL,
    email                 VARCHAR(200)  NULL,
    nationality           CHAR(2)       NULL,
    identification_type   VARCHAR(20)   NULL,
    identification_number VARCHAR(50)   NULL,
    notes                 VARCHAR(1000) NULL,
    created_by            BIGINT        NOT NULL,
    version               INT           NOT NULL DEFAULT 0,
    created_at            TIMESTAMP(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at            TIMESTAMP(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_guests_creator FOREIGN KEY (created_by) REFERENCES users (id),
    CONSTRAINT ck_guests_id_type CHECK (identification_type IN ('NATIONAL_ID', 'RESIDENCE_PERMIT', 'PASSPORT', 'OTHER')),
    KEY idx_guests_name (full_name),
    KEY idx_guests_phone (phone_digits)
);

-- What changed, without guests' personal data or passwords.
ALTER TABLE audit_log ADD COLUMN details VARCHAR(500) NULL;
