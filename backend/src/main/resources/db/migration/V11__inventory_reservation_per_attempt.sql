-- Inventory module, payments slice: a reservation now backs one payment attempt (ARCHITECTURE D11).
-- The first attempt takes over the checkout's reservation; a retry after a definitive failure makes a
-- NEW reservation, because a released reservation is never reused (PRD rule 6). So an order can now
-- have several reservations over time, but never more than one ACTIVE at once.

ALTER TABLE inventory_reservation ADD COLUMN payment_attempt_id UUID;

DROP INDEX inventory_reservation_order_ux;
CREATE UNIQUE INDEX inventory_reservation_active_order_ux ON inventory_reservation (customer_order_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX inventory_reservation_attempt_ux ON inventory_reservation (payment_attempt_id) WHERE payment_attempt_id IS NOT NULL;

-- A funding capture consumes the reservation: on_hand and reserved both go down (PRD AC4).
ALTER TABLE inventory_movement DROP CONSTRAINT inventory_movement_kind_ck;
ALTER TABLE inventory_movement ADD CONSTRAINT inventory_movement_kind_ck
    CHECK (kind IN ('ADJUSTMENT', 'RESERVE', 'RELEASE', 'CONSUME'));
