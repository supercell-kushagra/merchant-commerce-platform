-- Inventory module: one stock row per product, plus an append-only history of every change.
-- available = on_hand - reserved. The CHECK constraints are the last line of defence for the
-- PRD rule "inventory must never become negative", even if application code is wrong.

CREATE TABLE inventory_stock (
    product_id  UUID        NOT NULL,
    merchant_id UUID        NOT NULL,
    on_hand     INTEGER     NOT NULL,
    reserved    INTEGER     NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT inventory_stock_pk PRIMARY KEY (product_id),
    CONSTRAINT inventory_stock_on_hand_ck CHECK (on_hand >= 0),
    CONSTRAINT inventory_stock_reserved_ck CHECK (reserved >= 0),
    CONSTRAINT inventory_stock_available_ck CHECK (reserved <= on_hand)
);

CREATE TABLE inventory_movement (
    id             UUID         NOT NULL,
    product_id     UUID         NOT NULL,
    kind           VARCHAR(30)  NOT NULL,
    on_hand_delta  INTEGER      NOT NULL,
    reserved_delta INTEGER      NOT NULL,
    reason         VARCHAR(200) NOT NULL,
    actor_user_id  UUID,
    created_at     TIMESTAMPTZ  NOT NULL,
    CONSTRAINT inventory_movement_pk PRIMARY KEY (id),
    CONSTRAINT inventory_movement_stock_fk FOREIGN KEY (product_id) REFERENCES inventory_stock (product_id),
    CONSTRAINT inventory_movement_kind_ck CHECK (kind IN ('ADJUSTMENT'))
);

CREATE INDEX inventory_movement_product_ix ON inventory_movement (product_id, created_at);
