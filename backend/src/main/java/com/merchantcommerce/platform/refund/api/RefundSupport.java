package com.merchantcommerce.platform.refund.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the helpdesk module may see and do with refunds: look at them and try an existing one again. As for
 * administrators, there is no way to create a refund or to choose an amount.
 */
public interface RefundSupport {

    /**
     * @param status        PENDING until the money is back, then REFUNDED
     * @param failedAttempts how often the provider refused it so far
     * @param retryPossible it failed at least once, isn't paid and no attempt is running or unresolved
     */
    record Refund(UUID id, UUID merchantOrderId, String reason, long amountPaise, String status, int failedAttempts,
                  boolean retryPossible, Instant createdAt, Instant refundedAt) {
    }

    List<Refund> refundsOf(UUID customerOrderId);

    /**
     * Starts one more attempt, inside the caller's transaction. Call {@link #send} after it commits.
     *
     * @return the attempt's ID
     * @throws com.merchantcommerce.platform.common.web.NotFoundException if the refund is not part of this order
     * @throws com.merchantcommerce.platform.common.web.ConflictException if it is paid, still running, or over its limit
     */
    UUID startRetry(UUID refundId, UUID customerOrderId, UUID actorUserId);

    /** Sends a committed attempt to the provider, outside any transaction, and records the answer. */
    void send(UUID attemptId);

    /** Stops automatic attempts for a prepared sample refund, so that it waits for a person. */
    void stopAutomaticAttempts(UUID refundId);
}
