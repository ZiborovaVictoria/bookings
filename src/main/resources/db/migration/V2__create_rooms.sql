-- Rooms table. UUID primary keys, optimistic locking via version,
-- timestamps stored in UTC (timestamptz).
CREATE TABLE rooms (
    id          UUID PRIMARY KEY,
    name        VARCHAR(255) NOT NULL,
    capacity    INTEGER      NOT NULL CHECK (capacity > 0),
    location    VARCHAR(255),
    status      VARCHAR(16)  NOT NULL CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);

-- Index for the status filter used by room listing.
CREATE INDEX idx_rooms_status ON rooms (status);

-- Index for case-insensitive name search.
CREATE INDEX idx_rooms_name_lower ON rooms (LOWER(name));
