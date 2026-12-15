-- SkyCare DCS Ingest Schema: пассажиры, расписание рейсов, факты регистрации (посадочные талоны)

CREATE TABLE IF NOT EXISTS passengers (
    id              BIGSERIAL PRIMARY KEY,
    external_id     VARCHAR(64),
    surname         VARCHAR(100) NOT NULL,
    given_name      VARCHAR(100) NOT NULL,
    patronymic      VARCHAR(100),
    birth_date      DATE NOT NULL,
    gender          VARCHAR(1) NOT NULL CHECK (gender IN ('M', 'F')),
    citizenship     VARCHAR(3) NOT NULL,
    document_type   VARCHAR(24) NOT NULL,
    document_number VARCHAR(64) NOT NULL,
    phone           VARCHAR(32),
    email           VARCHAR(128),
    created_at      TIMESTAMP NOT NULL DEFAULT now(),
    CONSTRAINT uq_passengers_document UNIQUE (document_type, document_number)
);

CREATE INDEX IF NOT EXISTS idx_passengers_name ON passengers (surname, given_name);
CREATE INDEX IF NOT EXISTS idx_passengers_citizenship ON passengers (citizenship);

CREATE TABLE IF NOT EXISTS dcs_flights (
    id                  BIGSERIAL PRIMARY KEY,
    flight_number       VARCHAR(16) NOT NULL,
    carrier             VARCHAR(8) NOT NULL,
    flight_date         DATE NOT NULL,
    origin              VARCHAR(3) NOT NULL,
    destination         VARCHAR(3) NOT NULL,
    scheduled_departure TIMESTAMP NOT NULL,
    actual_departure    TIMESTAMP,
    aircraft_type       VARCHAR(32),
    capacity            INT NOT NULL DEFAULT 200,
    status              VARCHAR(24) NOT NULL DEFAULT 'scheduled',
    created_at          TIMESTAMP NOT NULL DEFAULT now(),
    CONSTRAINT uq_dcs_flights_num_date UNIQUE (flight_number, flight_date)
);

CREATE INDEX IF NOT EXISTS idx_dcs_flights_date ON dcs_flights (flight_date);
CREATE INDEX IF NOT EXISTS idx_dcs_flights_route ON dcs_flights (origin, destination);

CREATE TABLE IF NOT EXISTS check_ins (
    id              BIGSERIAL PRIMARY KEY,
    event_id        VARCHAR(64) NOT NULL,
    flight_id       BIGINT NOT NULL REFERENCES dcs_flights(id) ON DELETE CASCADE,
    passenger_id    BIGINT NOT NULL REFERENCES passengers(id) ON DELETE CASCADE,
    pnr             VARCHAR(12) NOT NULL,
    seat            VARCHAR(8) NOT NULL,
    compartment     VARCHAR(4) NOT NULL DEFAULT 'Y',
    sequence_number VARCHAR(10) NOT NULL DEFAULT '0001',
    barcode         VARCHAR(128) NOT NULL,
    dcs_provider    VARCHAR(32) NOT NULL DEFAULT 's7_dcs',
    checked_in      BOOLEAN NOT NULL DEFAULT TRUE,
    checked_in_at   TIMESTAMP NOT NULL,
    received_at     TIMESTAMP NOT NULL DEFAULT now(),
    CONSTRAINT uq_check_ins_event_id UNIQUE (event_id),
    CONSTRAINT uq_check_ins_flight_passenger UNIQUE (flight_id, passenger_id)
);

CREATE INDEX IF NOT EXISTS idx_check_ins_flight_id ON check_ins (flight_id);
CREATE INDEX IF NOT EXISTS idx_check_ins_pnr ON check_ins (pnr);
CREATE INDEX IF NOT EXISTS idx_check_ins_received_at ON check_ins (received_at DESC);
