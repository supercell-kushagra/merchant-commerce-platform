package com.merchantcommerce.platform.payment.api;

import java.util.UUID;

/** Creating and submitting payment attempts. Used by checkout, which orchestrates attempt start. */
public interface PaymentAttempts {

    /** Records a new IN_PROGRESS attempt. Runs inside the caller's transaction (the intent commit). */
    void open(UUID attemptId, UUID customerOrderId, UUID customerUserId, long amountPaise, String cardLast4);

    /**
     * Sends a committed attempt to the provider, OUTSIDE any transaction (ARCHITECTURE D4). If the
     * provider doesn't answer, the attempt becomes UNKNOWN; it is never assumed to have failed.
     *
     * @return the attempt's status afterwards
     */
    String submit(UUID attemptId, String cardNumber);

    /** Current status of an attempt that belongs to this customer, or "not found". */
    AttemptView view(UUID attemptId, UUID customerUserId);

    record AttemptView(UUID id, UUID customerOrderId, String status, long amountPaise) {
    }
}
