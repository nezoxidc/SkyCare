-- ============================================================================
-- SkyCare — Скрипт инициализации БД (PostgreSQL 16, идемпотентный)
-- ============================================================================
-- 10 таблиц с однословными именами в 2 логических схемах:
--   * dictionaries — справочники и стационарные ресурсы
--                    (airlines, airports, users, hotels, cells)
--   * data         — операционные данные
--                    (flights, delays, passes, transfers, baggage)
-- ============================================================================

CREATE SCHEMA IF NOT EXISTS dictionaries;
CREATE SCHEMA IF NOT EXISTS data;

-- ============================================================================
-- 1. СПРАВОЧНИКИ И РЕСУРСЫ (schema: dictionaries)
-- ============================================================================

CREATE TABLE IF NOT EXISTS dictionaries.airlines (
    id             BIGSERIAL PRIMARY KEY,
    iata_code      VARCHAR(3)   NOT NULL,
    name           VARCHAR(200) NOT NULL,
    contact_email  VARCHAR(160),
    contact_phone  VARCHAR(40),
    CONSTRAINT uq_airlines_iata UNIQUE (iata_code),
    CONSTRAINT chk_airlines_iata CHECK (iata_code ~ '^[A-Z0-9]{2,3}$')
);

CREATE TABLE IF NOT EXISTS dictionaries.airports (
    id         BIGSERIAL PRIMARY KEY,
    iata_code  VARCHAR(3)   NOT NULL,
    name       VARCHAR(200) NOT NULL,
    city       VARCHAR(120) NOT NULL,
    timezone   VARCHAR(64)  NOT NULL DEFAULT 'Europe/Moscow', -- для ФАП-82 (ночь 6ч / день 8ч по местному времени)
    CONSTRAINT uq_airports_iata UNIQUE (iata_code),
    CONSTRAINT chk_airports_iata CHECK (iata_code ~ '^[A-Z]{3}$')
);

CREATE TABLE IF NOT EXISTS dictionaries.users (
    id             BIGSERIAL PRIMARY KEY,
    login          VARCHAR(64)  NOT NULL,
    password_hash  VARCHAR(255),
    full_name      VARCHAR(200) NOT NULL,
    role           VARCHAR(32)  NOT NULL,
    airline_id     BIGINT       REFERENCES dictionaries.airlines(id) ON DELETE SET NULL,
    is_active      BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_users_login UNIQUE (login),
    CONSTRAINT chk_users_role CHECK (role IN ('airline_staff', 'admin'))
);

CREATE INDEX IF NOT EXISTS idx_users_airline
    ON dictionaries.users (airline_id)
    WHERE airline_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS dictionaries.hotels (
    id             BIGSERIAL PRIMARY KEY,
    name           VARCHAR(200) NOT NULL,
    address        VARCHAR(300) NOT NULL,
    city           VARCHAR(120) NOT NULL,
    airport_iata   VARCHAR(3),
    total_rooms    INTEGER      NOT NULL DEFAULT 50,
    contact_phone  VARCHAR(40),
    contact_email  VARCHAR(160),
    partner_name   VARCHAR(200),
    CONSTRAINT uq_hotels_name_city UNIQUE (name, city),
    CONSTRAINT chk_hotels_total_rooms CHECK (total_rooms > 0),
    CONSTRAINT chk_hotels_airport_iata CHECK (airport_iata IS NULL OR airport_iata ~ '^[A-Z]{3}$')
);

CREATE TABLE IF NOT EXISTS dictionaries.cells (
    id             BIGSERIAL PRIMARY KEY,
    cell_number    VARCHAR(32)  NOT NULL,
    airport_iata   VARCHAR(3),
    location       VARCHAR(200) NOT NULL,
    max_weight_kg  NUMERIC(6,2) NOT NULL DEFAULT 30.00,
    status         VARCHAR(24)  NOT NULL DEFAULT 'available',
    CONSTRAINT uq_cells_location_number UNIQUE (location, cell_number),
    CONSTRAINT chk_cells_weight CHECK (max_weight_kg > 0),
    CONSTRAINT chk_cells_status CHECK (status IN ('available', 'occupied', 'maintenance')),
    CONSTRAINT chk_cells_airport_iata CHECK (airport_iata IS NULL OR airport_iata ~ '^[A-Z]{3}$')
);

CREATE INDEX IF NOT EXISTS idx_cells_available
    ON dictionaries.cells (airport_iata, max_weight_kg)
    WHERE status = 'available';

-- ============================================================================
-- 2. РЕЙСЫ И ЗАДЕРЖКИ (schema: data)
-- ============================================================================

CREATE TABLE IF NOT EXISTS data.flights (
    id                    BIGSERIAL PRIMARY KEY,
    airline_id            BIGINT      NOT NULL REFERENCES dictionaries.airlines(id),
    flight_number         VARCHAR(16) NOT NULL,
    departure_airport_id  BIGINT      NOT NULL REFERENCES dictionaries.airports(id),
    arrival_airport_id    BIGINT      NOT NULL REFERENCES dictionaries.airports(id),
    scheduled_departure   TIMESTAMPTZ NOT NULL,
    actual_departure      TIMESTAMPTZ,
    status                VARCHAR(24) NOT NULL DEFAULT 'scheduled',
    CONSTRAINT uq_flights_number_dep UNIQUE (flight_number, scheduled_departure),
    CONSTRAINT chk_flights_diff_airports CHECK (departure_airport_id <> arrival_airport_id),
    CONSTRAINT chk_flights_status CHECK (status IN ('scheduled', 'delayed', 'departed', 'cancelled')),
    CONSTRAINT chk_flights_actual_ge_sched CHECK (actual_departure IS NULL OR actual_departure >= scheduled_departure)
);

CREATE INDEX IF NOT EXISTS idx_flights_status_dep
    ON data.flights (status, scheduled_departure);
CREATE INDEX IF NOT EXISTS idx_flights_airline_dep
    ON data.flights (airline_id, scheduled_departure);

CREATE TABLE IF NOT EXISTS data.delays (
    id                  BIGSERIAL PRIMARY KEY,
    flight_id           BIGINT      NOT NULL REFERENCES data.flights(id) ON DELETE CASCADE,
    delay_minutes       INTEGER     NOT NULL,
    new_departure_time  TIMESTAMPTZ NOT NULL,
    reason              VARCHAR(255),
    recorded_by         BIGINT      REFERENCES dictionaries.users(id) ON DELETE SET NULL,
    recorded_at         TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_delays_minutes CHECK (delay_minutes >= 0)
);

CREATE INDEX IF NOT EXISTS idx_delays_flight_rec
    ON data.delays (flight_id, recorded_at DESC, id DESC);

-- ============================================================================
-- 3. ТРАНСФЕРЫ (schema: data)
-- ============================================================================

CREATE TABLE IF NOT EXISTS data.transfers (
    id                  BIGSERIAL PRIMARY KEY,
    airport_iata        VARCHAR(3),
    direction           VARCHAR(20)  NOT NULL DEFAULT 'to_hotel',
    departure_location  VARCHAR(200) NOT NULL,
    arrival_location    VARCHAR(200) NOT NULL,
    departure_time      TIMESTAMPTZ  NOT NULL,
    vehicle_number      VARCHAR(32),
    capacity            INTEGER      NOT NULL DEFAULT 18,
    status              VARCHAR(24)  NOT NULL DEFAULT 'scheduled',
    CONSTRAINT chk_transfers_direction CHECK (direction IN ('to_hotel', 'to_airport')),
    CONSTRAINT chk_transfers_capacity CHECK (capacity > 0),
    CONSTRAINT chk_transfers_status CHECK (status IN ('scheduled', 'boarding', 'departed', 'completed', 'cancelled')),
    CONSTRAINT chk_transfers_airport_iata CHECK (airport_iata IS NULL OR airport_iata ~ '^[A-Z]{3}$')
);

CREATE INDEX IF NOT EXISTS idx_transfers_status_dep
    ON data.transfers (status, departure_time);

-- ============================================================================
-- 4. ПОСАДОЧНЫЕ ТАЛОНЫ (schema: data)
-- ============================================================================
-- Сухо и по факту: пассажир + рейс (с телефоном из посадочного) и ссылки на
-- выданные отель/трансфер. Права по ФАП-82 вычисляются по flights + delays.

CREATE TABLE IF NOT EXISTS data.passes (
    id               BIGSERIAL PRIMARY KEY,
    flight_id        BIGINT       NOT NULL REFERENCES data.flights(id) ON DELETE CASCADE,
    event_id         VARCHAR(80),                          -- ключ идемпотентности DCS (защита от дублей 409)
    pnr              VARCHAR(16)  NOT NULL,                -- код бронирования
    full_name        VARCHAR(255) NOT NULL,
    phone            VARCHAR(40),                          -- телефон из посадочного (для отправки SMS)
    seat_number      VARCHAR(16),
    barcode          VARCHAR(160),                         -- строка IATA BCBP
    scanned_at       TIMESTAMPTZ,                          -- время сканирования пассажиром в SkyCare

    transfer_id      BIGINT       REFERENCES data.transfers(id) ON DELETE SET NULL,
    transfer_status  VARCHAR(24),

    hotel_id         BIGINT       REFERENCES dictionaries.hotels(id) ON DELETE SET NULL,
    hotel_check_in   DATE,
    hotel_check_out  DATE,
    hotel_status     VARCHAR(24),

    CONSTRAINT uq_passes_flight_pnr_name UNIQUE (flight_id, pnr, full_name),
    CONSTRAINT chk_passes_transfer_status CHECK (
        transfer_status IS NULL OR transfer_status IN ('assigned', 'boarded', 'completed', 'cancelled')
    ),
    CONSTRAINT chk_passes_hotel_status CHECK (
        hotel_status IS NULL OR hotel_status IN ('booked', 'checked_in', 'checked_out', 'cancelled')
    ),
    CONSTRAINT chk_passes_hotel_dates CHECK (
        hotel_check_out IS NULL OR hotel_check_in IS NULL OR hotel_check_out >= hotel_check_in
    ),
    CONSTRAINT chk_passes_transfer_state CHECK (transfer_id IS NULL OR transfer_status IS NOT NULL),
    CONSTRAINT chk_passes_hotel_state CHECK (hotel_id IS NULL OR hotel_status IS NOT NULL)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_passes_event_id
    ON data.passes (event_id)
    WHERE event_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_passes_flight_barcode
    ON data.passes (flight_id, barcode)
    WHERE barcode IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_passes_flight_pnr
    ON data.passes (flight_id, pnr);

CREATE INDEX IF NOT EXISTS idx_passes_hotel_active
    ON data.passes (hotel_id, hotel_check_in)
    WHERE hotel_id IS NOT NULL AND hotel_status IN ('booked', 'checked_in');

CREATE INDEX IF NOT EXISTS idx_passes_transfer_active
    ON data.passes (transfer_id)
    WHERE transfer_id IS NOT NULL AND transfer_status IN ('assigned', 'boarded');

-- ============================================================================
-- 5. БАГАЖ И КАМЕРА ХРАНЕНИЯ (schema: data)
-- ============================================================================

CREATE TABLE IF NOT EXISTS data.baggage (
    id              BIGSERIAL PRIMARY KEY,
    pass_id         BIGINT       NOT NULL REFERENCES data.passes(id) ON DELETE CASCADE,
    tag_number      VARCHAR(64)  NOT NULL,
    weight_kg       NUMERIC(6,2),
    baggage_type    VARCHAR(24)  NOT NULL DEFAULT 'checked',
    status          VARCHAR(24)  NOT NULL DEFAULT 'registered',

    cell_id         BIGINT       REFERENCES dictionaries.cells(id) ON DELETE SET NULL,
    checked_in_at   TIMESTAMPTZ,
    checked_out_at  TIMESTAMPTZ,
    storage_status  VARCHAR(24)  NOT NULL DEFAULT 'not_stored',

    CONSTRAINT uq_baggage_tag UNIQUE (tag_number),
    CONSTRAINT chk_baggage_weight CHECK (weight_kg IS NULL OR weight_kg > 0),
    CONSTRAINT chk_baggage_type CHECK (baggage_type IN ('checked', 'carry_on', 'oversized')),
    CONSTRAINT chk_baggage_status CHECK (status IN ('registered', 'loaded', 'offloaded', 'claimed', 'lost')),
    CONSTRAINT chk_baggage_storage_status CHECK (storage_status IN ('not_stored', 'stored', 'returned')),
    CONSTRAINT chk_baggage_storage_dates CHECK (
        checked_out_at IS NULL OR checked_in_at IS NULL OR checked_out_at >= checked_in_at
    ),
    CONSTRAINT chk_baggage_cell_required CHECK (
        storage_status <> 'stored' OR cell_id IS NOT NULL
    )
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_baggage_active_cell
    ON data.baggage (cell_id)
    WHERE storage_status = 'stored' AND cell_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_baggage_pass
    ON data.baggage (pass_id);

-- ============================================================================
-- 6. ТРИГГЕРЫ СОГЛАСОВАННОСТИ И ПРЕДСТАВЛЕНИЯ (VIEWS)
-- ============================================================================

CREATE OR REPLACE FUNCTION data.sync_flight_on_delay()
RETURNS TRIGGER AS $$
BEGIN
    UPDATE data.flights
       SET actual_departure = NEW.new_departure_time,
           status           = CASE
                                  WHEN status IN ('departed', 'cancelled') THEN status
                                  WHEN NEW.delay_minutes > 0 THEN 'delayed'
                                  ELSE 'scheduled'
                              END
     WHERE id = NEW.flight_id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_delays_sync_flight ON data.delays;
CREATE TRIGGER trg_delays_sync_flight
    AFTER INSERT ON data.delays
    FOR EACH ROW
    EXECUTE FUNCTION data.sync_flight_on_delay();

CREATE OR REPLACE FUNCTION data.sync_cell_status()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.cell_id IS NOT NULL
       AND (OLD.cell_id IS DISTINCT FROM NEW.cell_id OR NEW.storage_status <> 'stored') THEN
        UPDATE dictionaries.cells
           SET status = 'available'
         WHERE id = OLD.cell_id AND status = 'occupied';
    END IF;

    IF NEW.cell_id IS NOT NULL AND NEW.storage_status = 'stored' THEN
        UPDATE dictionaries.cells
           SET status = 'occupied'
         WHERE id = NEW.cell_id;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_baggage_sync_cell ON data.baggage;
CREATE TRIGGER trg_baggage_sync_cell
    AFTER INSERT OR UPDATE OF cell_id, storage_status ON data.baggage
    FOR EACH ROW
    EXECUTE FUNCTION data.sync_cell_status();

CREATE OR REPLACE VIEW data.v_hotel_occupancy AS
SELECT
    h.id,
    h.name,
    h.city,
    h.airport_iata,
    h.total_rooms,
    COUNT(p.id) FILTER (WHERE p.hotel_status IN ('booked', 'checked_in')) AS occupied_rooms,
    GREATEST(0, h.total_rooms - COUNT(p.id) FILTER (WHERE p.hotel_status IN ('booked', 'checked_in'))) AS free_rooms
FROM dictionaries.hotels h
LEFT JOIN data.passes p ON p.hotel_id = h.id
GROUP BY h.id, h.name, h.city, h.airport_iata, h.total_rooms;

CREATE OR REPLACE VIEW data.v_transfer_occupancy AS
SELECT
    t.id,
    t.airport_iata,
    t.direction,
    t.departure_location,
    t.arrival_location,
    t.departure_time,
    t.vehicle_number,
    t.capacity,
    t.status,
    COUNT(p.id) FILTER (WHERE p.transfer_status IN ('assigned', 'boarded')) AS assigned_passengers,
    GREATEST(0, t.capacity - COUNT(p.id) FILTER (WHERE p.transfer_status IN ('assigned', 'boarded'))) AS free_seats
FROM data.transfers t
LEFT JOIN data.passes p ON p.transfer_id = t.id
GROUP BY t.id, t.airport_iata, t.direction, t.departure_location,
         t.arrival_location, t.departure_time, t.vehicle_number, t.capacity, t.status;

-- ============================================================================
-- 7. БАЗОВЫЕ СПРАВОЧНЫЕ ДАННЫЕ (ИДЕМПОТЕНТНЫЙ SEED)
-- ============================================================================

INSERT INTO dictionaries.airlines (iata_code, name, contact_email, contact_phone) VALUES
    ('S7', 'S7 Airlines',         'ops@s7.example',       '+7 800 700-07-07'),
    ('SU', 'Аэрофлот',            'ops@aeroflot.example', '+7 800 444-55-55'),
    ('U6', 'Уральские авиалинии', 'ops@uralair.example',  '+7 800 770-02-62'),
    ('DP', 'Победа',              'ops@pobeda.example',   '+7 809 505-47-77'),
    ('UT', 'UTair',               'ops@utair.example',    '+7 800 234-00-88'),
    ('FV', 'Россия',              'ops@rossiya.example',  '+7 800 444-55-55')
ON CONFLICT (iata_code) DO NOTHING;

INSERT INTO dictionaries.airports (iata_code, name, city, timezone) VALUES
    ('DME', 'Домодедово',          'Москва',           'Europe/Moscow'),
    ('SVO', 'Шереметьево',         'Москва',           'Europe/Moscow'),
    ('VKO', 'Внуково',             'Москва',           'Europe/Moscow'),
    ('LED', 'Пулково',             'Санкт-Петербург',  'Europe/Moscow'),
    ('OVB', 'Толмачёво',           'Новосибирск',      'Asia/Novosibirsk'),
    ('AER', 'Сочи',                'Сочи',             'Europe/Moscow'),
    ('KZN', 'Казань',              'Казань',           'Europe/Moscow'),
    ('SVX', 'Кольцово',            'Екатеринбург',     'Asia/Yekaterinburg'),
    ('IKT', 'Иркутск',             'Иркутск',          'Asia/Irkutsk'),
    ('KGD', 'Храброво',            'Калининград',      'Europe/Kaliningrad'),
    ('MRV', 'Минеральные Воды',    'Минеральные Воды', 'Europe/Moscow'),
    ('UFA', 'Уфа',                 'Уфа',              'Asia/Yekaterinburg'),
    ('KUF', 'Курумоч',             'Самара',           'Europe/Samara'),
    ('GOJ', 'Стригино',            'Нижний Новгород',  'Europe/Moscow'),
    ('VOG', 'Гумрак',              'Волгоград',        'Europe/Volgograd'),
    ('VVO', 'Кневичи',             'Владивосток',      'Asia/Vladivostok'),
    ('KHV', 'Новый',               'Хабаровск',        'Asia/Vladivostok'),
    ('KJA', 'Емельяново',          'Красноярск',       'Asia/Krasnoyarsk'),
    ('IST', 'Istanbul Airport',    'Стамбул',          'Europe/Istanbul'),
    ('AYT', 'Antalya Airport',     'Анталья',          'Europe/Istanbul'),
    ('DXB', 'Dubai International', 'Дубай',            'Asia/Dubai'),
    ('ALA', 'Алматы',              'Алматы',           'Asia/Almaty'),
    ('TAS', 'Ташкент',             'Ташкент',          'Asia/Tashkent'),
    ('PEK', 'Beijing Capital',     'Пекин',            'Asia/Shanghai'),
    ('EVN', 'Звартноц',            'Ереван',           'Asia/Yerevan'),
    ('MSQ', 'Минск-2',             'Минск',            'Europe/Minsk')
ON CONFLICT (iata_code) DO NOTHING;

INSERT INTO dictionaries.users (login, full_name, role, airline_id)
SELECT 'airline', 'Диспетчер S7 Airlines', 'airline_staff',
       (SELECT id FROM dictionaries.airlines WHERE iata_code = 'S7' LIMIT 1)
ON CONFLICT (login) DO NOTHING;

INSERT INTO dictionaries.users (login, full_name, role, airline_id)
VALUES ('admin', 'Администратор SkyCare', 'admin', NULL)
ON CONFLICT (login) DO NOTHING;

INSERT INTO dictionaries.hotels (name, address, city, airport_iata, total_rooms, contact_phone, contact_email, partner_name) VALUES
    ('Аэро Плаза',     'Шоссейная ул., 2',      'Санкт-Петербург', 'LED', 40, '+7 812 000-00-01', 'frontdesk@aeroplaza.example', 'Aero Plaza Partners'),
    ('Домодедово Эйр', 'Территория Аэропорт, 6', 'Москва',          'DME', 60, '+7 495 000-00-02', 'booking@dmeair.example',      'DME Hospitality'),
    ('Скайпорт Отель', 'просп. Мозжерина, 10',   'Новосибирск',     'OVB', 35, '+7 383 000-00-03', 'rooms@skyport-ovb.example',   'SkyPort Group')
ON CONFLICT (name, city) DO NOTHING;

INSERT INTO dictionaries.cells (cell_number, airport_iata, location, max_weight_kg, status) VALUES
    ('A-01', 'LED', 'Пулково, терминал 1, зона прилёта',     30.00, 'available'),
    ('A-02', 'LED', 'Пулково, терминал 1, зона прилёта',     30.00, 'available'),
    ('A-03', 'LED', 'Пулково, терминал 1, зона прилёта',     35.00, 'available'),
    ('B-01', 'DME', 'Домодедово, сектор B, камера хранения', 35.00, 'available'),
    ('B-02', 'DME', 'Домодедово, сектор B, камера хранения', 40.00, 'available')
ON CONFLICT (location, cell_number) DO NOTHING;

INSERT INTO data.transfers (airport_iata, direction, departure_location, arrival_location, departure_time, vehicle_number, capacity, status)
SELECT 'LED', 'to_hotel', 'Пулково, выход 3', 'Отель Аэро Плаза',
       CURRENT_TIMESTAMP + INTERVAL '1 hour', 'А777АА78', 18, 'scheduled'
WHERE NOT EXISTS (
    SELECT 1 FROM data.transfers WHERE vehicle_number = 'А777АА78' AND direction = 'to_hotel'
);

INSERT INTO data.transfers (airport_iata, direction, departure_location, arrival_location, departure_time, vehicle_number, capacity, status)
SELECT 'LED', 'to_airport', 'Отель Аэро Плаза', 'Пулково, терминал 1',
       CURRENT_TIMESTAMP + INTERVAL '7 hours', 'А777АА78', 18, 'scheduled'
WHERE NOT EXISTS (
    SELECT 1 FROM data.transfers WHERE vehicle_number = 'А777АА78' AND direction = 'to_airport'
);
