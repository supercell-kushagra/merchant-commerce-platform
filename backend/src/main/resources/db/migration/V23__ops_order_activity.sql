-- Ops module: a read-only projection built from events, so administrators can see what happened to
-- an order, in order, without querying every module. The event ID as primary key means a redelivered
-- event can never add a second row.

CREATE TABLE ops_order_activity (
    event_id          UUID        NOT NULL,
    customer_order_id UUID        NOT NULL,
    event_type        VARCHAR(60) NOT NULL,
    occurred_at       TIMESTAMPTZ NOT NULL,
    details           JSONB       NOT NULL,
    recorded_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ops_order_activity_pk PRIMARY KEY (event_id)
);

CREATE INDEX ops_order_activity_order_ix ON ops_order_activity (customer_order_id, occurred_at);
