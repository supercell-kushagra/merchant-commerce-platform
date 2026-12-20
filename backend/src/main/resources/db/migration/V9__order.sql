-- Order module: one customer order per checkout, one merchant order per merchant in it, and the
-- order lines with the price snapshot taken at checkout (later catalogue price changes never alter them).
-- Statuses grow with later slices (payment, fulfilment); the CHECK lists grow with them.

CREATE TABLE order_customer_order (
    id               UUID        NOT NULL,
    customer_user_id UUID        NOT NULL,
    status           VARCHAR(30) NOT NULL,
    total_paise      BIGINT      NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    expires_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT order_customer_order_pk PRIMARY KEY (id),
    CONSTRAINT order_customer_order_status_ck CHECK (status IN ('PENDING_PAYMENT', 'EXPIRED')),
    CONSTRAINT order_customer_order_total_ck CHECK (total_paise > 0)
);

CREATE INDEX order_customer_order_customer_ix ON order_customer_order (customer_user_id, created_at DESC);
-- Lets the expiry job find due orders without scanning every order.
CREATE INDEX order_customer_order_due_ix ON order_customer_order (expires_at) WHERE status = 'PENDING_PAYMENT';

CREATE TABLE order_merchant_order (
    id                UUID        NOT NULL,
    customer_order_id UUID        NOT NULL,
    merchant_id       UUID        NOT NULL,
    status            VARCHAR(30) NOT NULL,
    subtotal_paise    BIGINT      NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT order_merchant_order_pk PRIMARY KEY (id),
    CONSTRAINT order_merchant_order_customer_order_fk FOREIGN KEY (customer_order_id) REFERENCES order_customer_order (id),
    CONSTRAINT order_merchant_order_status_ck CHECK (status IN ('UNFUNDED', 'EXPIRED')),
    CONSTRAINT order_merchant_order_subtotal_ck CHECK (subtotal_paise > 0)
);

-- PRD: items for the same merchant form ONE merchant order.
CREATE UNIQUE INDEX order_merchant_order_one_per_merchant_ux ON order_merchant_order (customer_order_id, merchant_id);
CREATE INDEX order_merchant_order_merchant_ix ON order_merchant_order (merchant_id, created_at DESC);

CREATE TABLE order_line (
    id                UUID         NOT NULL,
    merchant_order_id UUID         NOT NULL,
    product_id        UUID         NOT NULL,
    product_name      VARCHAR(120) NOT NULL,
    unit_price_paise  BIGINT       NOT NULL,
    quantity          INTEGER      NOT NULL,
    line_total_paise  BIGINT       NOT NULL,
    CONSTRAINT order_line_pk PRIMARY KEY (id),
    CONSTRAINT order_line_merchant_order_fk FOREIGN KEY (merchant_order_id) REFERENCES order_merchant_order (id),
    CONSTRAINT order_line_quantity_ck CHECK (quantity > 0),
    CONSTRAINT order_line_price_ck CHECK (unit_price_paise > 0),
    -- The stored total must always equal price x quantity.
    CONSTRAINT order_line_total_ck CHECK (line_total_paise = unit_price_paise * quantity)
);

CREATE UNIQUE INDEX order_line_product_ux ON order_line (merchant_order_id, product_id);
