-- Pre-aggregated daily room usage statistics, produced by the statistics job.
CREATE TABLE room_statistics (
    room_id           UUID                     NOT NULL REFERENCES rooms (id),
    day               DATE                     NOT NULL,
    confirmed_count   BIGINT                   NOT NULL DEFAULT 0,
    occupied_seconds  BIGINT                   NOT NULL DEFAULT 0,
    calculated_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (room_id, day)
);
