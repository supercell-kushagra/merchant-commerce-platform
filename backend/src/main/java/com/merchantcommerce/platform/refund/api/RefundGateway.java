package com.merchantcommerce.platform.refund.api;

import java.util.UUID;

/**
 * The port to the payment provider's refund API. The MVP plugs in the simulator. Never called inside a
 * database transaction (ARCHITECTURE D4): the attempt is committed first, then the provider is asked.
 *
 * <p>Our refund attempt ID is the provider's idempotency key: sending the same attempt again never
 * refunds twice. That is what makes it safe to replay an UNKNOWN attempt with the same identity.
 */
public interface RefundGateway {

    /**
     * Asks the provider to refund part or all of a captured payment and waits for its answer.
     *
     * @throws RefundTimeoutException if no answer came back: the refund may or may not have happened
     */
    Result refund(UUID refundAttemptId, UUID paymentAttemptId, long amountPaise);

    /** The provider's authoritative view of a refund, for reconciliation. */
    Status status(UUID refundAttemptId);

    record Result(boolean succeeded, String failureReason) {
        public static Result success() {
            return new Result(true, null);
        }

        public static Result failure(String reason) {
            return new Result(false, reason);
        }
    }

    enum Status {
        SUCCEEDED,
        FAILED,
        /** The provider never received this refund: proof it was not made, so it is safe to send again. */
        NOT_FOUND
    }

    class RefundTimeoutException extends RuntimeException {
        public RefundTimeoutException(String message) {
            super(message);
        }
    }
}
