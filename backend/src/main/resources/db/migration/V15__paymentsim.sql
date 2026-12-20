-- Payment simulator: stands in for an external payment provider (ARCHITECTURE D10). These tables are
-- "the provider's database"; the platform never reads them, it only talks to the simulator through
-- the PaymentGateway port and receives its signed webhooks over HTTP.

CREATE TABLE paymentsim_charge (
    attempt_id   UUID        NOT NULL,  -- our attempt ID is the provider's idempotency key
    amount_paise BIGINT      NOT NULL,
    scenario     VARCHAR(20) NOT NULL,
    status       VARCHAR(20) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT paymentsim_charge_pk PRIMARY KEY (attempt_id),
    CONSTRAINT paymentsim_charge_status_ck CHECK (status IN ('PENDING', 'CAPTURED', 'FAILED'))
);

-- Webhooks waiting to be sent, retried with backoff until the platform answers 2xx.
CREATE TABLE paymentsim_delivery (
    id           UUID         NOT NULL,
    attempt_id   UUID         NOT NULL,
    event_id     VARCHAR(100) NOT NULL,
    body         TEXT         NOT NULL,
    due_at       TIMESTAMPTZ  NOT NULL,
    tries        INTEGER      NOT NULL DEFAULT 0,
    delivered_at TIMESTAMPTZ,
    CONSTRAINT paymentsim_delivery_pk PRIMARY KEY (id)
);

CREATE INDEX paymentsim_delivery_due_ix ON paymentsim_delivery (due_at) WHERE delivered_at IS NULL;
