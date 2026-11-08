-- Transactional outbox: events written in the same transaction as the state
-- change, published asynchronously by the outbox publisher.
CREATE TABLE outbox_events (
    id               UUID PRIMARY KEY,
    aggregate_id     VARCHAR(255) NOT NULL,
    event_type       VARCHAR(64)  NOT NULL,
    payload          TEXT         NOT NULL,
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at     TIMESTAMP WITH TIME ZONE,
    attempt_count    INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Index on publishedAt/nextAttemptAt: publisher polls for unpublished events
-- whose next attempt is due.
CREATE INDEX idx_outbox_events_unpublished ON outbox_events (published_at, next_attempt_at);

-- Idempotent consumer bookkeeping: guarantees each event is processed at most
-- once per consumer.
CREATE TABLE processed_events (
    consumer_name  VARCHAR(64)              NOT NULL,
    event_id       UUID                     NOT NULL,
    processed_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (consumer_name, event_id)
);
