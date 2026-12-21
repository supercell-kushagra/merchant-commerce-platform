package com.merchantcommerce.platform.refund.api;

import java.util.UUID;

/** Records what the platform owes customers. Refund attempts arrive with the refunds slice. */
public interface RefundObligations {

    /**
     * A capture that did not fund its order must be refunded in full (PRD rule 7). Exactly one
     * obligation per attempt, however often this is called. Runs inside the caller's transaction.
     *
     * @return true if this call created the obligation
     */
    boolean openForNonFundingCapture(UUID paymentAttemptId, UUID customerOrderId, long amountPaise);

    enum MerchantOrderTrigger { MERCHANT_REJECTION, DEADLINE_REJECTION, ADMIN_CANCELLATION }

    /**
     * A funded merchant order was rejected or cancelled: its full subtotal is owed back, attributed to
     * the attempt that funded the order (PRD rule 13). Exactly one obligation per merchant order.
     * Runs inside the caller's transaction.
     *
     * @return true if this call created the obligation
     */
    boolean openForMerchantOrder(MerchantOrderTrigger trigger, UUID merchantOrderId, UUID customerOrderId,
                                 UUID fundingAttemptId, long amountPaise);
}
