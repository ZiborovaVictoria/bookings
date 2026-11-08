-- Bookings table. UUID primary keys, optimistic locking via version,
-- all instants stored in UTC (timestamptz).
CREATE TABLE bookings (
    id                     UUID PRIMARY KEY,
    room_id                UUID         NOT NULL REFERENCES rooms (id),
    organizer_id           VARCHAR(255) NOT NULL,
    title                  VARCHAR(255) NOT NULL,
    starts_at              TIMESTAMP WITH TIME ZONE NOT NULL,
    ends_at                TIMESTAMP WITH TIME ZONE NOT NULL,
    status                 VARCHAR(16)  NOT NULL CHECK (status IN ('PENDING', 'CONFIRMED', 'CANCELLED', 'EXPIRED')),
    confirmation_deadline  TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at             TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at             TIMESTAMP WITH TIME ZONE NOT NULL,
    version                BIGINT       NOT NULL DEFAULT 0
);

-- Index on status and deadline: expiry sweep and deadline checks.
CREATE INDEX idx_bookings_status_deadline ON bookings (status, confirmation_deadline);

-- Index on roomId/time: overlap checks, availability search, per-room search.
CREATE INDEX idx_bookings_room_id_starts_at ON bookings (room_id, starts_at);

-- Index on organizer: "my bookings" searches.
CREATE INDEX idx_bookings_organizer_id ON bookings (organizer_id);
