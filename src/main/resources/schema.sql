CREATE TABLE IF NOT EXISTS reservation (
    id CHAR(36) PRIMARY KEY,
    booking_day DATE NOT NULL,
    booking_hour INTEGER NOT NULL,
    customer_name VARCHAR(50) NOT NULL,
    phone VARCHAR(11) NOT NULL,
    cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    active_slot INTEGER GENERATED ALWAYS AS (CASE WHEN cancelled = FALSE THEN 1 ELSE NULL END),
    CONSTRAINT uq_reservation_slot UNIQUE (booking_day, booking_hour, active_slot),
    INDEX ix_reservation_phone (phone, cancelled, booking_day)
);

CREATE TABLE IF NOT EXISTS sms_outbox (
    id CHAR(36) PRIMARY KEY,
    reservation_id CHAR(36) NOT NULL,
    event_type VARCHAR(10) NOT NULL,
    phone VARCHAR(11) NOT NULL,
    body VARCHAR(200) NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'PENDING',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    first_attempt_at DATETIME(6),
    lease_until DATETIME(6),
    lease_token CHAR(36),
    message_id VARCHAR(100),
    last_error VARCHAR(50),
    CONSTRAINT fk_sms_reservation FOREIGN KEY (reservation_id) REFERENCES reservation(id),
    CONSTRAINT uq_sms_event UNIQUE (reservation_id, event_type),
    INDEX ix_sms_due (status, next_attempt_at)
);
