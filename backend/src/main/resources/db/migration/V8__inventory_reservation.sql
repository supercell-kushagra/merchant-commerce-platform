-- Inventory module: a reservation holds stock for one customer order. It moves ACTIVE -> RELEASED
-- (expiry, payment failure) or ACTIVE -> CONSUMED (payment captured), exactly once.

CREATE TABLE inventory_reservation (
    id                UUID        NOT NULL,
    customer_order_id UUID        NOT NULL,
    status            VARCHAR(20) NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    closed_at         TIMESTAMPTZ,
    CONSTRAINT inventory_reservation_pk PRIMARY KEY (id),
    CONSTRAINT inventory_reservation_status_ck CHECK (status IN ('ACTIVE', 'RELEASED', 'CONSUMED')),
    CONSTRAINT inventory_reservation_closed_ck CHECK ((status = 'ACTIVE') = (closed_at IS NULL))
);

-- One reservation per customer order.
CREATE UNIQUE INDEX inventory_reservation_order_ux ON inventory_reservation (customer_order_id);

CREATE TABLE inventory_reservation_line (
    reservation_id UUID    NOT NULL,
    product_id     UUID    NOT NULL,
    quantity       INTEGER NOT NULL,
    CONSTRAINT inventory_reservation_line_pk PRIMARY KEY (reservation_id, product_id),
    CONSTRAINT inventory_reservation_line_reservation_fk FOREIGN KEY (reservation_id) REFERENCES inventory_reservation (id),
    CONSTRAINT inventory_reservation_line_stock_fk FOREIGN KEY (product_id) REFERENCES inventory_stock (product_id),
    CONSTRAINT inventory_reservation_line_quantity_ck CHECK (quantity > 0)
);

-- Stock history now also records reservations and their release.
ALTER TABLE inventory_movement DROP CONSTRAINT inventory_movement_kind_ck;
ALTER TABLE inventory_movement ADD CONSTRAINT inventory_movement_kind_ck
    CHECK (kind IN ('ADJUSTMENT', 'RESERVE', 'RELEASE'));
