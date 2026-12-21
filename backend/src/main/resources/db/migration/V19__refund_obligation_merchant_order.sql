-- Refund module, merchant slice. A rejected or cancelled merchant order is refunded in full, from the
-- attempt that funded the order (PRD rule 13). One obligation per merchant order, whatever the reason.

ALTER TABLE refund_obligation ADD COLUMN merchant_order_id UUID;

ALTER TABLE refund_obligation DROP CONSTRAINT refund_obligation_trigger_ck;
ALTER TABLE refund_obligation ADD CONSTRAINT refund_obligation_trigger_ck
    CHECK (trigger_type IN ('NON_FUNDING_CAPTURE', 'MERCHANT_REJECTION', 'DEADLINE_REJECTION', 'ADMIN_CANCELLATION'));
ALTER TABLE refund_obligation ADD CONSTRAINT refund_obligation_merchant_order_ck
    CHECK ((trigger_type = 'NON_FUNDING_CAPTURE') = (merchant_order_id IS NULL));

CREATE UNIQUE INDEX refund_obligation_merchant_order_ux ON refund_obligation (merchant_order_id) WHERE merchant_order_id IS NOT NULL;
