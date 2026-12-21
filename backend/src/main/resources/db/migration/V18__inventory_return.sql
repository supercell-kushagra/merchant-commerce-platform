-- Inventory module, merchant slice. Stock sold to a merchant order comes back on the shelf when that
-- order is rejected or cancelled. Exactly once per merchant order: the primary key makes a second
-- return a no-op, even if the caller ran twice (PRD AC15, AC22).

CREATE TABLE inventory_return (
    merchant_order_id UUID        NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT inventory_return_pk PRIMARY KEY (merchant_order_id)
);

ALTER TABLE inventory_movement DROP CONSTRAINT inventory_movement_kind_ck;
ALTER TABLE inventory_movement ADD CONSTRAINT inventory_movement_kind_ck
    CHECK (kind IN ('ADJUSTMENT', 'RESERVE', 'RELEASE', 'CONSUME', 'RETURN'));
