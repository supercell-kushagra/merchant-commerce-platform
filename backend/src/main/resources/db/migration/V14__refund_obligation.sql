-- Refund module, first table. An obligation is what the platform OWES; refund attempts (how it is
-- paid back) arrive with the refunds slice. One obligation per triggering event, enforced by the
-- unique key, however often the trigger is processed (PRD rule 13).

CREATE TABLE refund_obligation (
    id                 UUID        NOT NULL,
    trigger_type       VARCHAR(40) NOT NULL,
    trigger_id         UUID        NOT NULL,
    payment_attempt_id UUID        NOT NULL,
    customer_order_id  UUID        NOT NULL,
    amount_paise       BIGINT      NOT NULL,
    status             VARCHAR(20) NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT refund_obligation_pk PRIMARY KEY (id),
    CONSTRAINT refund_obligation_trigger_ux UNIQUE (trigger_type, trigger_id),
    CONSTRAINT refund_obligation_trigger_ck CHECK (trigger_type IN ('NON_FUNDING_CAPTURE')),
    CONSTRAINT refund_obligation_status_ck CHECK (status IN ('OUTSTANDING')),
    CONSTRAINT refund_obligation_amount_ck CHECK (amount_paise > 0)
);
