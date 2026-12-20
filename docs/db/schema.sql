-- ============================================================================
-- SkyCare — Скрипт инициализации БД (PostgreSQL 16, идемпотентный)
-- ============================================================================
-- 9 таблиц с однословными именами в 2 логических схемах:
--   * dictionaries — справочники и размещение в отелях
--                    (airlines, airports, users, hotels)
--   * data         — операционные данные
--                    (flights, delays, passes, baggage, transfers)
-- ============================================================================

CREATE SCHEMA IF NOT EXISTS dictionaries;
CREATE SCHEMA IF NOT EXISTS data;

-- ============================================================================
-- 1. БАЗОВЫЕ СПРАВОЧНИКИ (schema: dictionaries)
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

-- ============================================================================
-- 2. РЕЙСЫ, ЗАДЕРЖКИ И ПОСАДОЧНЫЕ ТАЛОНЫ (schema: data)
-- ============================================================================
-- Создаются до dictionaries.hotels, так как hotels.pass_id ссылается на data.passes(id).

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
    CONSTRAINT chk_flights_status CHECK (status IN ('scheduled', 'delayed', 'departed', 'cancelled'))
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

CREATE TABLE IF NOT EXISTS data.passes (
    id           BIGSERIAL PRIMARY KEY,
    flight_id    BIGINT       NOT NULL REFERENCES data.flights(id) ON DELETE CASCADE,
    pnr          VARCHAR(16)  NOT NULL,
    full_name    VARCHAR(255) NOT NULL,
    phone        VARCHAR(40),
    seat_number  VARCHAR(16),
    barcode      VARCHAR(160),
    scanned_at   TIMESTAMPTZ,
    CONSTRAINT uq_passes_flight_pnr_name UNIQUE (flight_id, pnr, full_name)
);

CREATE INDEX IF NOT EXISTS idx_passes_flight_pnr
    ON data.passes (flight_id, pnr);

CREATE UNIQUE INDEX IF NOT EXISTS uq_passes_flight_barcode
    ON data.passes (flight_id, barcode)
    WHERE barcode IS NOT NULL;

-- ============================================================================
-- 3. ОТЕЛИ / РАЗМЕЩЕНИЕ ПАССАЖИРОВ (schema: dictionaries)
-- ============================================================================

CREATE TABLE IF NOT EXISTS dictionaries.hotels (
    id               BIGSERIAL PRIMARY KEY,
    pass_id          BIGINT       NOT NULL REFERENCES data.passes(id) ON DELETE CASCADE,
    name             VARCHAR(200) NOT NULL,
    address          VARCHAR(300) NOT NULL,
    city             VARCHAR(120) NOT NULL,
    airport_iata     VARCHAR(3),
    total_rooms      INTEGER      NOT NULL DEFAULT 50,
    contact_phone    VARCHAR(40),
    contact_email    VARCHAR(160),
    partner_name     VARCHAR(200),
    hotel_check_in   DATE         NOT NULL,
    hotel_check_out  DATE         NOT NULL,
    hotel_status     VARCHAR(24)  NOT NULL DEFAULT 'booked',
    CONSTRAINT chk_hotels_total_rooms CHECK (total_rooms > 0),
    CONSTRAINT chk_hotels_airport_iata CHECK (airport_iata IS NULL OR airport_iata ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_hotels_dates CHECK (hotel_check_out >= hotel_check_in),
    CONSTRAINT chk_hotels_status CHECK (hotel_status IN ('booked', 'checked_in', 'checked_out', 'cancelled'))
);

CREATE INDEX IF NOT EXISTS idx_hotels_name_city
    ON dictionaries.hotels (name, city);

CREATE INDEX IF NOT EXISTS idx_hotels_pass
    ON dictionaries.hotels (pass_id);

-- ============================================================================
-- 4. БАГАЖ И ТРАНСФЕРЫ (schema: data)
-- ============================================================================

CREATE TABLE IF NOT EXISTS data.baggage (
    id              BIGSERIAL PRIMARY KEY,
    pass_id         BIGINT       NOT NULL REFERENCES data.passes(id) ON DELETE CASCADE,
    tag_number      VARCHAR(64)  NOT NULL,
    weight_kg       NUMERIC(6,2),
    baggage_type    VARCHAR(24)  NOT NULL DEFAULT 'checked',
    status          VARCHAR(24)  NOT NULL DEFAULT 'registered',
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
    )
);

CREATE INDEX IF NOT EXISTS idx_baggage_pass
    ON data.baggage (pass_id);

CREATE TABLE IF NOT EXISTS data.transfers (
    id                  BIGSERIAL PRIMARY KEY,
    pass_id             BIGINT       NOT NULL REFERENCES data.passes(id) ON DELETE CASCADE,
    airport_iata        VARCHAR(3),
    direction           VARCHAR(20)  NOT NULL DEFAULT 'to_hotel',
    departure_location  VARCHAR(200) NOT NULL,
    arrival_location    VARCHAR(200) NOT NULL,
    departure_time      TIMESTAMPTZ  NOT NULL,
    vehicle_number      VARCHAR(32),
    capacity            INTEGER      NOT NULL DEFAULT 18,
    status              VARCHAR(24)  NOT NULL DEFAULT 'scheduled',
    transfer_status     VARCHAR(24)  NOT NULL DEFAULT 'assigned',
    CONSTRAINT chk_transfers_airport_iata CHECK (airport_iata IS NULL OR airport_iata ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_transfers_direction CHECK (direction IN ('to_hotel', 'to_airport')),
    CONSTRAINT chk_transfers_capacity CHECK (capacity > 0),
    CONSTRAINT chk_transfers_status CHECK (status IN ('scheduled', 'boarding', 'departed', 'completed', 'cancelled')),
    CONSTRAINT chk_transfers_transfer_status CHECK (transfer_status IN ('assigned', 'boarded', 'completed', 'cancelled'))
);

CREATE INDEX IF NOT EXISTS idx_transfers_pass
    ON data.transfers (pass_id);

CREATE INDEX IF NOT EXISTS idx_transfers_status_dep
    ON data.transfers (status, departure_time);

-- ============================================================================
-- 5. ТРИГГЕР СОГЛАСОВАННОСТИ РЕЙСОВ И ЗАДЕРЖЕК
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

-- ============================================================================
-- 6. МИНИМАЛЬНЫЕ СИСТЕМНЫЕ СПРАВОЧНИКИ (IATA-коды и учётные записи персонала)
-- ============================================================================
-- Операционные таблицы (flights, delays, passes, baggage, transfers) и
-- размещения в отелях (hotels) намеренно остаются пустыми — в работе
-- они заполняются из API эмуляторов и кабинета сотрудника авиакомпании.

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
