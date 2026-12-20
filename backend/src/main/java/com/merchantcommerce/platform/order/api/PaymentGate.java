package com.merchantcommerce.platform.order.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A customer order as seen by "start a payment attempt", read under the order's row lock.
 *
 * @param quantities product ID → quantity from the checkout's snapshot, for a retry's re-reservation
 */
public record PaymentGate(UUID orderId, String status, String currentAttemptStatus, long totalPaise,
                          Instant expiresAt, Map<UUID, Integer> quantities) {

    public boolean attemptRunning() {
        return "IN_PROGRESS".equals(currentAttemptStatus) || "UNKNOWN".equals(currentAttemptStatus);
    }

    /** The previous attempt failed definitively, so a new attempt needs a new reservation. */
    public boolean isRetry() {
        return "FAILED".equals(currentAttemptStatus);
    }
}
