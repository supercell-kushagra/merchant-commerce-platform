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
}
