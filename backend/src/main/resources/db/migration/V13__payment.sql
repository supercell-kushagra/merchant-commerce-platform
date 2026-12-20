-- Payment module. An attempt is one try to charge the customer for a customer order.
--   IN_PROGRESS -> CAPTURED | FAILED | UNKNOWN;  UNKNOWN -> CAPTURED | FAILED (reconciliation or a late
--   callback);  FAILED -> CAPTURED (a late capture: never funds, always refunded). CAPTURED is final.

CREATE TABLE payment_attempt (
    id                UUID        NOT NULL,
    customer_order_id UUID        NOT NULL,
    customer_user_id  UUID        NOT NULL,
    amount_paise      BIGINT      NOT NULL,
    card_last4        CHAR(4)     NOT NULL,
    status            VARCHAR(20) NOT NULL,
    funding           BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL,
    captured_at       TIMESTAMPTZ,
    unknown_since     TIMESTAMPTZ,
    next_reconcile_at TIMESTAMPTZ,
    reconcile_count   INTEGER     NOT NULL DEFAULT 0,
    escalated_at      TIMESTAMPTZ,
    CONSTRAINT payment_attempt_pk PRIMARY KEY (id),
    CONSTRAINT payment_attempt_status_ck CHECK (status IN ('IN_PROGRESS', 'CAPTURED', 'FAILED', 'UNKNOWN')),
    CONSTRAINT payment_attempt_amount_ck CHECK (amount_paise > 0),
    CONSTRAINT payment_attempt_captured_ck CHECK ((status = 'CAPTURED') = (captured_at IS NOT NULL)),
    CONSTRAINT payment_attempt_funding_ck CHECK (NOT funding OR status = 'CAPTURED'),
    CONSTRAINT payment_attempt_reconcile_ck CHECK (status <> 'UNKNOWN' OR (unknown_since IS NOT NULL AND next_reconcile_at IS NOT NULL))
);

-- PRD rule 5: only one attempt may be in progress (or UNKNOWN) per customer order.
CREATE UNIQUE INDEX payment_attempt_one_active_ux ON payment_attempt (customer_order_id) WHERE status IN ('IN_PROGRESS', 'UNKNOWN');
-- PRD rule 7: at most one capture funds an order.
CREATE UNIQUE INDEX payment_attempt_one_funding_ux ON payment_attempt (customer_order_id) WHERE funding;
CREATE INDEX payment_attempt_reconcile_ix ON payment_attempt (next_reconcile_at) WHERE status = 'UNKNOWN';
CREATE INDEX payment_attempt_in_progress_ix ON payment_attempt (created_at) WHERE status = 'IN_PROGRESS';

-- Webhook inbox: the provider's event ID is the primary key, so a redelivered event is detected by the
-- database even when two copies arrive at the same instant (PRD AC11).
CREATE TABLE payment_webhook_event (
    provider_event_id  VARCHAR(100) NOT NULL,
    payment_attempt_id UUID         NOT NULL,
    event_type         VARCHAR(40)  NOT NULL,
    payload            TEXT         NOT NULL,
    received_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT payment_webhook_event_pk PRIMARY KEY (provider_event_id)
);

-- Alerts for administrators: one per (kind, attempt), even if the cause is processed repeatedly.
CREATE TABLE payment_alert (
    id                 UUID        NOT NULL,
    kind               VARCHAR(40) NOT NULL,
    payment_attempt_id UUID        NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT payment_alert_pk PRIMARY KEY (id),
    CONSTRAINT payment_alert_kind_ck CHECK (kind IN ('NON_FUNDING_CAPTURE', 'UNKNOWN_ESCALATED')),
    CONSTRAINT payment_alert_once_ux UNIQUE (kind, payment_attempt_id)
);
