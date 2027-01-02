package com.merchantcommerce.platform.refund.api;

import java.util.List;
import java.util.UUID;

/**
 * Records what the platform owes customers. Paying it back (attempts, retries, reconciliation) is
 * internal to the refund module.
 */
public interface RefundObligations {

    /**
     * A capture that did not fund its order must be refunded in full (PRD rule 7). Exactly one
     * obligation per attempt, however often this is called. Runs inside the caller's transaction.
     *
     * @param amountPaise the captured amount, which is also the limit for refunds from this attempt
     * @return true if this call created the obligation
     */
    boolean openForNonFundingCapture(UUID paymentAttemptId, UUID customerOrderId, long amountPaise);

    enum MerchantOrderTrigger { MERCHANT_REJECTION, DEADLINE_REJECTION, ADMIN_CANCELLATION }

    /**
     * A funded merchant order was rejected or cancelled: its full subtotal is owed back, attributed to
     * the attempt that funded the order (PRD rule 13). Exactly one obligation per merchant order.
     * Runs inside the caller's transaction.
     *
     * @param amountPaise         the merchant order's allocation (its subtotal)
     * @param fundingCapturePaise what the funding attempt captured: the limit across all its refunds
     * @param sample              the order was prepared for the support demo: administrators' lists and figures
     *                            leave its refund out
     * @return true if this call created the obligation
     */
    boolean openForMerchantOrder(MerchantOrderTrigger trigger, UUID merchantOrderId, UUID customerOrderId,
                                 UUID fundingAttemptId, long amountPaise, long fundingCapturePaise, boolean sample);

    /**
     * Refund progress for the customer's view of an order. Deliberately coarse: PENDING until the
     * money is back, whatever retries or escalations are happening behind it.
     */
    List<RefundSummary> forCustomerOrder(UUID customerOrderId);

    record RefundSummary(UUID merchantOrderId, String reason, long amountPaise, String status) {
    }
}
