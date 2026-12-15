-- Безопасное обратно-совместимое расширение общей БД команды SkyCare (схемы data и dictionaries) для модуля DCS (S7).
-- Все новые колонки nullable (NULL по умолчанию) — существующие 16 таблиц и данные команды не затрагиваются.

ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS external_id VARCHAR(64);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS surname VARCHAR(120);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS given_name VARCHAR(120);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS patronymic VARCHAR(120);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS birth_date DATE;
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS gender VARCHAR(8);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS citizenship VARCHAR(8);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS document_type VARCHAR(32);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS document_number VARCHAR(64);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS phone VARCHAR(40);
ALTER TABLE data.passengers ADD COLUMN IF NOT EXISTS email VARCHAR(160);

CREATE UNIQUE INDEX IF NOT EXISTS uq_passengers_doc
    ON data.passengers (document_type, document_number)
    WHERE document_type IS NOT NULL AND document_number IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_passengers_surname ON data.passengers (surname);

ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS event_id VARCHAR(80);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS pnr VARCHAR(16);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS compartment VARCHAR(4);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS sequence_number VARCHAR(16);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS barcode VARCHAR(128);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS passenger_phone VARCHAR(40);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS dcs_provider VARCHAR(32);
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS checked_in BOOLEAN DEFAULT TRUE;
ALTER TABLE dictionaries.boarding_passes ADD COLUMN IF NOT EXISTS checked_in_at TIMESTAMPTZ;

CREATE UNIQUE INDEX IF NOT EXISTS uq_boarding_passes_event_id
    ON dictionaries.boarding_passes (event_id)
    WHERE event_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_boarding_passes_flight_pnr ON dictionaries.boarding_passes (flight_id, pnr);
CREATE UNIQUE INDEX IF NOT EXISTS idx_flights_number_dep ON data.flights (flight_number, scheduled_departure);
