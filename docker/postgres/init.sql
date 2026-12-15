-- SkyCare PostgreSQL 16 initialization script (idempotent)
-- Schemas: data (core entities) & dictionaries (operational/event records)

CREATE SCHEMA IF NOT EXISTS data;
CREATE SCHEMA IF NOT EXISTS dictionaries;

-- ============================================================================
-- 1. Core reference & entity tables (schema: data)
-- ============================================================================

CREATE TABLE IF NOT EXISTS data.airlines (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(200) NOT NULL,
    iata_code   VARCHAR(3)   NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_airlines_iata_code UNIQUE (iata_code)
);

CREATE TABLE IF NOT EXISTS data.airports (
    id          BIGSERIAL PRIMARY KEY,
    iata_code   VARCHAR(3)   NOT NULL,
    name        VARCHAR(200) NOT NULL,
    city        VARCHAR(120) NOT NULL,
    country     VARCHAR(120) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_airports_iata_code UNIQUE (iata_code)
);

CREATE TABLE IF NOT EXISTS data.employees (
    id          BIGSERIAL PRIMARY KEY,
    full_name   VARCHAR(200) NOT NULL,
    role        VARCHAR(64)  NOT NULL,
    airline_id  BIGINT       REFERENCES data.airlines(id) ON DELETE SET NULL,
    email       VARCHAR(160),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS data.flights (
    id                    BIGSERIAL PRIMARY KEY,
    airline_id            BIGINT       NOT NULL REFERENCES data.airlines(id),
    flight_number         VARCHAR(16)  NOT NULL,
    departure_airport_id  BIGINT       NOT NULL REFERENCES data.airports(id),
    arrival_airport_id    BIGINT       NOT NULL REFERENCES data.airports(id),
    scheduled_departure   TIMESTAMPTZ  NOT NULL,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_flights_number_dep
    ON data.flights (flight_number, scheduled_departure);
CREATE INDEX IF NOT EXISTS idx_flights_airline
    ON data.flights (airline_id);

CREATE TABLE IF NOT EXISTS data.passengers (
    id               BIGSERIAL PRIMARY KEY,
    full_name        VARCHAR(255) NOT NULL,
    external_id      VARCHAR(64),
    surname          VARCHAR(120),
    given_name       VARCHAR(120),
    patronymic       VARCHAR(120),
    birth_date       DATE,
    gender           VARCHAR(8),
    citizenship      VARCHAR(8),
    document_type    VARCHAR(32),
    document_number  VARCHAR(64),
    phone            VARCHAR(40),
    email            VARCHAR(160),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_passengers_doc
    ON data.passengers (document_type, document_number)
    WHERE document_type IS NOT NULL AND document_number IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_passengers_surname
    ON data.passengers (surname);

CREATE TABLE IF NOT EXISTS data.hotels (
    id             BIGSERIAL PRIMARY KEY,
    name           VARCHAR(200) NOT NULL,
    address        VARCHAR(300) NOT NULL,
    city           VARCHAR(120) NOT NULL,
    contact_phone  VARCHAR(40),
    partner_name   VARCHAR(200),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS data.transfers (
    id                  BIGSERIAL PRIMARY KEY,
    departure_location  VARCHAR(200) NOT NULL,
    arrival_location    VARCHAR(200) NOT NULL,
    departure_time      TIMESTAMPTZ  NOT NULL,
    vehicle_number      VARCHAR(32),
    capacity            INTEGER      NOT NULL DEFAULT 16 CHECK (capacity > 0),
    status              VARCHAR(32)  NOT NULL DEFAULT 'scheduled',
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ============================================================================
-- 2. Operational & event tables (schema: dictionaries + data.baggage)
-- ============================================================================

CREATE TABLE IF NOT EXISTS dictionaries.flight_delays (
    id                  BIGSERIAL PRIMARY KEY,
    flight_id           BIGINT      NOT NULL REFERENCES data.flights(id) ON DELETE CASCADE,
    delay_minutes       INTEGER     NOT NULL CHECK (delay_minutes >= 0),
    new_departure_time  TIMESTAMPTZ NOT NULL,
    recorded_by         BIGINT      REFERENCES data.employees(id) ON DELETE SET NULL,
    recorded_at         TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_flight_delays_flight_rec
    ON dictionaries.flight_delays (flight_id, recorded_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS dictionaries.boarding_passes (
    id               BIGSERIAL PRIMARY KEY,
    passenger_id     BIGINT       NOT NULL REFERENCES data.passengers(id) ON DELETE CASCADE,
    flight_id        BIGINT       NOT NULL REFERENCES data.flights(id) ON DELETE CASCADE,
    seat_number      VARCHAR(16),
    scanned_at       TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    event_id         VARCHAR(80),
    pnr              VARCHAR(16),
    compartment      VARCHAR(4),
    sequence_number  VARCHAR(16),
    barcode          VARCHAR(128),
    passenger_phone  VARCHAR(40),
    dcs_provider     VARCHAR(32),
    checked_in       BOOLEAN      NOT NULL DEFAULT TRUE,
    checked_in_at    TIMESTAMPTZ,
    CONSTRAINT uq_boarding_passes_flight_passenger UNIQUE (flight_id, passenger_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_boarding_passes_event_id
    ON dictionaries.boarding_passes (event_id)
    WHERE event_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_boarding_passes_flight_pnr
    ON dictionaries.boarding_passes (flight_id, pnr);

CREATE TABLE IF NOT EXISTS data.baggage (
    id                  BIGSERIAL PRIMARY KEY,
    boarding_pass_id    BIGINT       NOT NULL REFERENCES dictionaries.boarding_passes(id) ON DELETE CASCADE,
    baggage_tag_number  VARCHAR(64)  NOT NULL,
    baggage_type        VARCHAR(32)  NOT NULL DEFAULT 'checked',
    weight_kg           NUMERIC(6,2),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_baggage_boarding_pass
    ON data.baggage (boarding_pass_id);

CREATE TABLE IF NOT EXISTS dictionaries.eligibility_checks (
    id                 BIGSERIAL PRIMARY KEY,
    boarding_pass_id   BIGINT      NOT NULL REFERENCES dictionaries.boarding_passes(id) ON DELETE CASCADE,
    flight_id          BIGINT      NOT NULL REFERENCES data.flights(id) ON DELETE CASCADE,
    delay_minutes      INTEGER     NOT NULL DEFAULT 0,
    rules_version      VARCHAR(64),
    eligible_hotel     BOOLEAN     NOT NULL DEFAULT FALSE,
    eligible_transfer  BOOLEAN     NOT NULL DEFAULT FALSE,
    eligible_baggage   BOOLEAN     NOT NULL DEFAULT FALSE,
    checked_at         TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_eligibility_checks_flight
    ON dictionaries.eligibility_checks (flight_id);
CREATE INDEX IF NOT EXISTS idx_eligibility_checks_bp
    ON dictionaries.eligibility_checks (boarding_pass_id);

CREATE TABLE IF NOT EXISTS dictionaries.provided_services (
    id                    BIGSERIAL PRIMARY KEY,
    eligibility_check_id  BIGINT      NOT NULL REFERENCES dictionaries.eligibility_checks(id) ON DELETE CASCADE,
    service_type          VARCHAR(32) NOT NULL,
    status                VARCHAR(32) NOT NULL DEFAULT 'planned',
    voucher_code          VARCHAR(64),
    provided_at           TIMESTAMPTZ,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_provided_services_check
    ON dictionaries.provided_services (eligibility_check_id);
CREATE INDEX IF NOT EXISTS idx_provided_services_status
    ON dictionaries.provided_services (status);

CREATE TABLE IF NOT EXISTS dictionaries.hotel_bookings (
    id                   BIGSERIAL PRIMARY KEY,
    hotel_id             BIGINT      NOT NULL REFERENCES data.hotels(id) ON DELETE CASCADE,
    passenger_id         BIGINT      NOT NULL REFERENCES data.passengers(id) ON DELETE CASCADE,
    provided_service_id  BIGINT      REFERENCES dictionaries.provided_services(id) ON DELETE SET NULL,
    check_in_date        DATE        NOT NULL,
    check_out_date       DATE        NOT NULL,
    status               VARCHAR(32) NOT NULL DEFAULT 'booked',
    created_at           TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_hotel_bookings_hotel_status
    ON dictionaries.hotel_bookings (hotel_id, status);

CREATE TABLE IF NOT EXISTS dictionaries.transfer_passengers (
    id                   BIGSERIAL PRIMARY KEY,
    transfer_id          BIGINT      NOT NULL REFERENCES data.transfers(id) ON DELETE CASCADE,
    passenger_id         BIGINT      NOT NULL REFERENCES data.passengers(id) ON DELETE CASCADE,
    provided_service_id  BIGINT      REFERENCES dictionaries.provided_services(id) ON DELETE SET NULL,
    status               VARCHAR(32) NOT NULL DEFAULT 'assigned',
    created_at           TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_transfer_passengers_transfer_status
    ON dictionaries.transfer_passengers (transfer_id, status);

CREATE TABLE IF NOT EXISTS dictionaries.storage_cells (
    id             BIGSERIAL PRIMARY KEY,
    cell_number    VARCHAR(32)  NOT NULL,
    location       VARCHAR(200) NOT NULL,
    max_weight_kg  NUMERIC(6,2) NOT NULL DEFAULT 30.00,
    status         VARCHAR(32)  NOT NULL DEFAULT 'available',
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_storage_cells_number UNIQUE (cell_number)
);

CREATE TABLE IF NOT EXISTS dictionaries.storage_bookings (
    id                   BIGSERIAL PRIMARY KEY,
    storage_cell_id      BIGINT      NOT NULL REFERENCES dictionaries.storage_cells(id) ON DELETE CASCADE,
    baggage_id           BIGINT      NOT NULL REFERENCES data.baggage(id) ON DELETE CASCADE,
    provided_service_id  BIGINT      REFERENCES dictionaries.provided_services(id) ON DELETE SET NULL,
    status               VARCHAR(32) NOT NULL DEFAULT 'active',
    checked_in_at        TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    checked_out_at       TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_storage_bookings_cell_status
    ON dictionaries.storage_bookings (storage_cell_id, status);

-- ============================================================================
-- 3. Minimal clean reference seed data (idempotent)
-- ============================================================================

INSERT INTO data.airlines (name, iata_code) VALUES
    ('S7 Airlines', 'S7'),
    ('Аэрофлот', 'SU'),
    ('Уральские авиалинии', 'U6'),
    ('Победа', 'DP'),
    ('UTair', 'UT'),
    ('Россия', 'FV')
ON CONFLICT (iata_code) DO NOTHING;

INSERT INTO data.airports (iata_code, name, city, country) VALUES
    ('DME', 'Домодедово', 'Москва', 'Россия'),
    ('SVO', 'Шереметьево', 'Москва', 'Россия'),
    ('VKO', 'Внуково', 'Москва', 'Россия'),
    ('LED', 'Пулково', 'Санкт-Петербург', 'Россия'),
    ('OVB', 'Толмачёво', 'Новосибирск', 'Россия'),
    ('AER', 'Сочи', 'Сочи', 'Россия'),
    ('KZN', 'Казань', 'Казань', 'Россия'),
    ('SVX', 'Кольцово', 'Екатеринбург', 'Россия'),
    ('IKT', 'Иркутск', 'Иркутск', 'Россия'),
    ('KGD', 'Храброво', 'Калининград', 'Россия'),
    ('MRV', 'Минеральные Воды', 'Минеральные Воды', 'Россия'),
    ('UFA', 'Уфа', 'Уфа', 'Россия'),
    ('KUF', 'Курумоч', 'Самара', 'Россия'),
    ('GOJ', 'Стригино', 'Нижний Новгород', 'Россия'),
    ('VOG', 'Гумрак', 'Волгоград', 'Россия'),
    ('VVO', 'Кневичи', 'Владивосток', 'Россия'),
    ('KHV', 'Новый', 'Хабаровск', 'Россия'),
    ('KJA', 'Емельяново', 'Красноярск', 'Россия'),
    ('IST', 'Istanbul Airport', 'Стамбул', 'Турция'),
    ('AYT', 'Antalya Airport', 'Анталья', 'Турция'),
    ('DXB', 'Dubai International', 'Дубай', 'ОАЭ'),
    ('ALA', 'Алматы', 'Алматы', 'Казахстан'),
    ('TAS', 'Ташкент', 'Ташкент', 'Узбекистан'),
    ('PEK', 'Beijing Capital', 'Пекин', 'Китай'),
    ('EVN', 'Звартноц', 'Ереван', 'Армения'),
    ('MSQ', 'Минск-2', 'Минск', 'Беларусь')
ON CONFLICT (iata_code) DO NOTHING;

INSERT INTO data.employees (full_name, role, airline_id, email)
SELECT 'Диспетчер S7 Airlines', 'airline_employee',
       (SELECT id FROM data.airlines WHERE iata_code = 'S7' LIMIT 1),
       'dispatch@s7.example'
WHERE NOT EXISTS (
    SELECT 1 FROM data.employees WHERE role = 'airline_employee'
);

INSERT INTO data.hotels (name, address, city, contact_phone, partner_name)
SELECT 'Аэро Плаза', 'Шоссейная ул., 2', 'Санкт-Петербург', '+7 812 000-00-00', 'Aero Plaza Partners'
WHERE NOT EXISTS (
    SELECT 1 FROM data.hotels WHERE name = 'Аэро Плаза'
);

INSERT INTO data.transfers (departure_location, arrival_location, departure_time, vehicle_number, capacity, status)
SELECT 'Терминал 1, выход 3', 'Отель Аэро Плаза', CURRENT_TIMESTAMP + INTERVAL '1 hour', 'А777АА78', 18, 'scheduled'
WHERE NOT EXISTS (
    SELECT 1 FROM data.transfers WHERE vehicle_number = 'А777АА78'
);

INSERT INTO dictionaries.storage_cells (cell_number, location, max_weight_kg, status) VALUES
    ('A-01', 'Терминал 1, зона прилёта', 30.00, 'available'),
    ('A-02', 'Терминал 1, зона прилёта', 30.00, 'available'),
    ('A-03', 'Терминал 1, зона прилёта', 35.00, 'available'),
    ('B-01', 'Терминал 1, камера хранения B', 40.00, 'available'),
    ('B-02', 'Терминал 1, камера хранения B', 40.00, 'available')
ON CONFLICT (cell_number) DO NOTHING;
