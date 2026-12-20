-- Order module, payments slice. The customer order keeps its own copy of the current payment
-- attempt's status (ARCHITECTURE §4: order never calls payment) and the attempt that funded it.

ALTER TABLE order_customer_order
    ALTER COLUMN expires_at DROP NOT NULL,
    ADD COLUMN current_attempt_id     UUID,
    ADD COLUMN current_attempt_status VARCHAR(20),
    ADD COLUMN funding_attempt_id     UUID,
    ADD COLUMN funded_at              TIMESTAMPTZ;

ALTER TABLE order_customer_order DROP CONSTRAINT order_customer_order_status_ck;
ALTER TABLE order_customer_order ADD CONSTRAINT order_customer_order_status_ck
    CHECK (status IN ('PENDING_PAYMENT', 'PROCESSING', 'EXPIRED'));

ALTER TABLE order_customer_order ADD CONSTRAINT order_customer_order_attempt_status_ck
    CHECK (current_attempt_status IN ('IN_PROGRESS', 'UNKNOWN', 'FAILED', 'CAPTURED'));

-- Funded exactly when PROCESSING (PRD: at most one capture funds an order; no fulfilment without one).
ALTER TABLE order_customer_order ADD CONSTRAINT order_customer_order_funding_ck
    CHECK ((status = 'PROCESSING') = (funding_attempt_id IS NOT NULL AND funded_at IS NOT NULL));

-- While unpaid, there is an expiry deadline EXACTLY when no attempt is running. An attempt that is in
-- progress or UNKNOWN can therefore never be expired by the job (PRD: UNKNOWN does not expire).
ALTER TABLE order_customer_order ADD CONSTRAINT order_customer_order_deadline_ck
    CHECK (status <> 'PENDING_PAYMENT'
           OR (expires_at IS NULL) = (COALESCE(current_attempt_status, 'NONE') IN ('IN_PROGRESS', 'UNKNOWN')));

-- A funded merchant order waits for the merchant's decision until a deadline fixed at funding time
-- (PRD: changing the configured window later does not move existing deadlines).
ALTER TABLE order_merchant_order ADD COLUMN decision_deadline TIMESTAMPTZ;

ALTER TABLE order_merchant_order DROP CONSTRAINT order_merchant_order_status_ck;
ALTER TABLE order_merchant_order ADD CONSTRAINT order_merchant_order_status_ck
    CHECK (status IN ('UNFUNDED', 'EXPIRED', 'PENDING_DECISION'));
ALTER TABLE order_merchant_order ADD CONSTRAINT order_merchant_order_deadline_ck
    CHECK (status <> 'PENDING_DECISION' OR decision_deadline IS NOT NULL);
