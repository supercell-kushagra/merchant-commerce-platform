-- Payment simulator: the provider's record of refunds. The refund attempt ID is the idempotency key,
-- so replaying an UNKNOWN refund with the same identity never refunds twice (PRD rule 14).

CREATE TABLE paymentsim_refund (
    refund_id    UUID         NOT NULL,
    attempt_id   UUID         NOT NULL,  -- the charge being refunded
    amount_paise BIGINT       NOT NULL,
    status       VARCHAR(20)  NOT NULL,
    reason       VARCHAR(200),
    created_at   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT paymentsim_refund_pk PRIMARY KEY (refund_id),
    CONSTRAINT paymentsim_refund_status_ck CHECK (status IN ('SUCCEEDED', 'FAILED'))
);

CREATE INDEX paymentsim_refund_charge_ix ON paymentsim_refund (attempt_id);
