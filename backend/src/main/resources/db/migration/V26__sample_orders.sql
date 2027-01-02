-- Orders prepared for the support site's demo go through the marketplace's real steps, but they are no
-- business. Administrators' lists and figures leave them out. Otherwise a hundred demos would hide a real
-- failed refund, and every demo would look like income.
ALTER TABLE order_customer_order ADD COLUMN sample BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE refund_obligation ADD COLUMN sample BOOLEAN NOT NULL DEFAULT FALSE;

-- The ones that exist already. Only prepared orders can contain anything from the two sample stores (V25).
UPDATE order_customer_order SET sample = TRUE WHERE id IN (
    SELECT customer_order_id FROM order_merchant_order
    WHERE merchant_id IN ('5a3b1e00-0000-4000-8000-000000000011', '5a3b1e00-0000-4000-8000-000000000012'));
UPDATE refund_obligation SET sample = TRUE WHERE customer_order_id IN (SELECT id FROM order_customer_order WHERE sample);
