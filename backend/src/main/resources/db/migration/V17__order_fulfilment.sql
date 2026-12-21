-- Order module, merchant slice. After funding, each merchant order is decided and fulfilled on its own:
--   PENDING_DECISION -> ACCEPTED -> SHIPPED -> DELIVERED
--   PENDING_DECISION -> REJECTED (by the merchant, or automatically at the decision deadline)
--   ACCEPTED -> CANCELLED (administrator, only before shipping: PRD open question 6, decided 2026-12-21)

ALTER TABLE order_merchant_order
    ADD COLUMN rejection_reason VARCHAR(20),
    ADD COLUMN decided_at       TIMESTAMPTZ,
    ADD COLUMN shipped_at       TIMESTAMPTZ,
    ADD COLUMN delivered_at     TIMESTAMPTZ,
    ADD COLUMN cancelled_at     TIMESTAMPTZ;

ALTER TABLE order_merchant_order DROP CONSTRAINT order_merchant_order_status_ck;
ALTER TABLE order_merchant_order ADD CONSTRAINT order_merchant_order_status_ck
    CHECK (status IN ('UNFUNDED', 'EXPIRED', 'PENDING_DECISION', 'ACCEPTED', 'REJECTED', 'SHIPPED', 'DELIVERED', 'CANCELLED'));
ALTER TABLE order_merchant_order ADD CONSTRAINT order_merchant_order_rejection_ck
    CHECK ((status = 'REJECTED') = (rejection_reason IS NOT NULL));
ALTER TABLE order_merchant_order ADD CONSTRAINT order_merchant_order_rejection_reason_ck
    CHECK (rejection_reason IN ('MERCHANT', 'DEADLINE'));
ALTER TABLE order_merchant_order ADD CONSTRAINT order_merchant_order_shipped_ck
    CHECK (status NOT IN ('SHIPPED', 'DELIVERED') OR shipped_at IS NOT NULL);

-- Lets the deadline job find due decisions without scanning every merchant order.
CREATE INDEX order_merchant_order_decision_due_ix ON order_merchant_order (decision_deadline) WHERE status = 'PENDING_DECISION';

-- The customer order's aggregate status (PRD section 8, plus open question 7 decided 2026-12-21:
-- delivered + rejected/cancelled + still in progress is PARTIALLY_FULFILLED).
ALTER TABLE order_customer_order DROP CONSTRAINT order_customer_order_status_ck;
ALTER TABLE order_customer_order ADD CONSTRAINT order_customer_order_status_ck
    CHECK (status IN ('PENDING_PAYMENT', 'EXPIRED', 'PROCESSING', 'PARTIALLY_FULFILLED', 'PARTIALLY_COMPLETED',
                      'CANCELLED', 'COMPLETED'));
ALTER TABLE order_customer_order DROP CONSTRAINT order_customer_order_funding_ck;
ALTER TABLE order_customer_order ADD CONSTRAINT order_customer_order_funding_ck
    CHECK ((status IN ('PENDING_PAYMENT', 'EXPIRED')) = (funding_attempt_id IS NULL)
           AND (funding_attempt_id IS NULL) = (funded_at IS NULL));
