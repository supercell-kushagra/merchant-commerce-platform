-- Refund module, refunds slice. An obligation is paid back by refund attempts (PRD rule 14).
--
-- Limits (PRD rule 13, AC19), enforced in the database as well as in code:
--   * Per obligation: at most one attempt that is running, UNKNOWN or succeeded (partial unique index).
--     So a second attempt can't start while one is unresolved, and an obligation can't be paid twice.
--     An attempt's amount is always the obligation's full amount, which is the merchant-order allocation
--     or the non-funding capture.
--   * Per captured payment: refund_capacity.committed_paise (running + UNKNOWN + succeeded attempts)
--     can never exceed captured_paise (CHECK). Capacity is reserved when an attempt starts and given
--     back only when that attempt definitively fails.

ALTER TABLE refund_obligation DROP CONSTRAINT refund_obligation_status_ck;
ALTER TABLE refund_obligation ADD CONSTRAINT refund_obligation_status_ck CHECK (status IN ('OUTSTANDING', 'REFUNDED'));

ALTER TABLE refund_obligation
    ADD COLUMN failed_attempts INTEGER     NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at TIMESTAMPTZ,
    ADD COLUMN escalated_at    TIMESTAMPTZ,
    ADD COLUMN refunded_at     TIMESTAMPTZ;

UPDATE refund_obligation SET next_attempt_at = created_at;

ALTER TABLE refund_obligation ALTER COLUMN next_attempt_at SET NOT NULL;
ALTER TABLE refund_obligation ADD CONSTRAINT refund_obligation_refunded_ck
    CHECK ((status = 'REFUNDED') = (refunded_at IS NOT NULL));
ALTER TABLE refund_obligation ADD CONSTRAINT refund_obligation_failed_attempts_ck CHECK (failed_attempts >= 0);

CREATE INDEX refund_obligation_due_ix ON refund_obligation (next_attempt_at)
    WHERE status = 'OUTSTANDING' AND escalated_at IS NULL;

CREATE TABLE refund_capacity (
    payment_attempt_id UUID   NOT NULL,
    captured_paise     BIGINT NOT NULL,
    committed_paise    BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT refund_capacity_pk PRIMARY KEY (payment_attempt_id),
    CONSTRAINT refund_capacity_captured_ck CHECK (captured_paise > 0),
    CONSTRAINT refund_capacity_limit_ck CHECK (committed_paise >= 0 AND committed_paise <= captured_paise)
);

-- Obligations created before this slice. The captured amount is copied once from the payment attempt;
-- from now on the module that opens an obligation passes it in.
INSERT INTO refund_capacity (payment_attempt_id, captured_paise)
SELECT DISTINCT o.payment_attempt_id, a.amount_paise
FROM refund_obligation o JOIN payment_attempt a ON a.id = o.payment_attempt_id;

CREATE TABLE refund_attempt (
    id                 UUID         NOT NULL,  -- also the provider's idempotency key
    obligation_id      UUID         NOT NULL,
    payment_attempt_id UUID         NOT NULL,
    amount_paise       BIGINT       NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    requested_by       UUID,                   -- the administrator for a manual retry; null for the system
    failure_reason     VARCHAR(200),
    unknown_since      TIMESTAMPTZ,
    next_check_at      TIMESTAMPTZ,
    check_count        INTEGER      NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL,
    completed_at       TIMESTAMPTZ,
    CONSTRAINT refund_attempt_pk PRIMARY KEY (id),
    CONSTRAINT refund_attempt_obligation_fk FOREIGN KEY (obligation_id) REFERENCES refund_obligation (id),
    CONSTRAINT refund_attempt_capacity_fk FOREIGN KEY (payment_attempt_id) REFERENCES refund_capacity (payment_attempt_id),
    CONSTRAINT refund_attempt_amount_ck CHECK (amount_paise > 0),
    CONSTRAINT refund_attempt_status_ck CHECK (status IN ('IN_PROGRESS', 'UNKNOWN', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT refund_attempt_completed_ck CHECK ((status IN ('SUCCEEDED', 'FAILED')) = (completed_at IS NOT NULL)),
    CONSTRAINT refund_attempt_unknown_ck CHECK (status <> 'UNKNOWN' OR (unknown_since IS NOT NULL AND next_check_at IS NOT NULL))
);

CREATE UNIQUE INDEX refund_attempt_unresolved_or_succeeded_ux ON refund_attempt (obligation_id)
    WHERE status IN ('IN_PROGRESS', 'UNKNOWN', 'SUCCEEDED');
CREATE INDEX refund_attempt_obligation_ix ON refund_attempt (obligation_id, created_at);
CREATE INDEX refund_attempt_check_ix ON refund_attempt (next_check_at) WHERE status = 'UNKNOWN';
CREATE INDEX refund_attempt_in_progress_ix ON refund_attempt (created_at) WHERE status = 'IN_PROGRESS';
