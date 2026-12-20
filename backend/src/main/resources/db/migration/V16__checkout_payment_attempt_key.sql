-- Checkout module: idempotency keys for "start payment attempt" / "retry payment" (PRD AC23).
-- Same design as checkout_idempotency_key: scoped per customer, request fingerprint, stored result.

CREATE TABLE checkout_payment_attempt_key (
    customer_user_id   UUID         NOT NULL,
    idempotency_key    VARCHAR(100) NOT NULL,
    request_hash       CHAR(64)     NOT NULL,
    payment_attempt_id UUID         NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT checkout_payment_attempt_key_pk PRIMARY KEY (customer_user_id, idempotency_key)
);
