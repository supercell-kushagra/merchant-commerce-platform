-- Checkout module: remembers each successful checkout by (user, Idempotency-Key). The unique key is what
-- makes a repeated or concurrent request with the same key safe: the database lets only one through.

CREATE TABLE checkout_idempotency_key (
    customer_user_id  UUID         NOT NULL,
    idempotency_key   VARCHAR(100) NOT NULL,
    request_hash      CHAR(64)     NOT NULL,
    customer_order_id UUID         NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT checkout_idempotency_key_pk PRIMARY KEY (customer_user_id, idempotency_key)
);
