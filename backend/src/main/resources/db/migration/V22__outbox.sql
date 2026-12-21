-- Outbox module (ARCHITECTURE §6). Business transactions insert their events here, in the same
-- transaction as the change they describe, so an event exists exactly when its change committed.
-- A relay publishes unpublished rows to Kafka in `position` order and marks them published.
-- Delivery is at least once; consumers make it effectively once with outbox_processed_event.

CREATE TABLE outbox_event (
    position         BIGSERIAL    NOT NULL,
    id               UUID         NOT NULL,  -- the envelope's eventId
    topic            VARCHAR(100) NOT NULL,
    aggregate_type   VARCHAR(50)  NOT NULL,
    aggregate_id     UUID         NOT NULL,  -- also the Kafka key: one aggregate's events stay in order
    event_type       VARCHAR(60)  NOT NULL,
    schema_version   INTEGER      NOT NULL,
    payload          JSONB        NOT NULL,
    occurred_at      TIMESTAMPTZ  NOT NULL,
    published_at     TIMESTAMPTZ,
    publish_attempts INTEGER      NOT NULL DEFAULT 0,
    last_error       VARCHAR(500),
    next_attempt_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT outbox_event_pk PRIMARY KEY (id),
    CONSTRAINT outbox_event_position_ux UNIQUE (position)
);

CREATE INDEX outbox_event_unpublished_ix ON outbox_event (position) WHERE published_at IS NULL;
CREATE INDEX outbox_event_published_ix ON outbox_event (published_at) WHERE published_at IS NOT NULL;

-- Idempotent consumers: a consumer inserts (its name, event ID) in the same transaction as its own
-- changes. A redelivered event finds the row and is skipped.
CREATE TABLE outbox_processed_event (
    consumer     VARCHAR(60) NOT NULL,
    event_id     UUID        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT outbox_processed_event_pk PRIMARY KEY (consumer, event_id)
);

-- Messages a consumer could not process after its retries, copied from the dead-letter topics so
-- administrators can see them. One row per Kafka record, however often it is redelivered.
CREATE TABLE outbox_dead_letter (
    id            UUID         NOT NULL,
    topic         VARCHAR(120) NOT NULL,
    partition_no  INTEGER      NOT NULL,
    record_offset BIGINT       NOT NULL,
    record_key    VARCHAR(100),
    payload       TEXT,
    error         TEXT,
    received_at   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT outbox_dead_letter_pk PRIMARY KEY (id),
    CONSTRAINT outbox_dead_letter_record_ux UNIQUE (topic, partition_no, record_offset)
);
