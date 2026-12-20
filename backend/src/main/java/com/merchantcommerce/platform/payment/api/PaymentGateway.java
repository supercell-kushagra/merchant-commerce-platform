package com.merchantcommerce.platform.payment.api;

import java.util.UUID;

/**
 * The port to a payment provider (ARCHITECTURE D10). The MVP plugs in the simulator; a real provider
 * would be another implementation. Never called inside a database transaction (D4).
 *
 * <p>Our attempt ID is the provider's idempotency key: calling {@code charge} again for the same
 * attempt never charges twice.
 */
public interface PaymentGateway {

    /**
     * Asks the provider to charge. The outcome arrives later by webhook.
     *
     * @throws ProviderTimeoutException if no answer came back: the charge may or may not have happened
     */
    void charge(UUID attemptId, long amountPaise, String cardNumber);

    /** The provider's authoritative view of a charge, for reconciliation. */
    ProviderStatus status(UUID attemptId);

    enum ProviderStatus {
        CAPTURED,
        FAILED,
        /** The provider has it but has not finished. */
        PENDING,
        /** The provider never received this charge: authoritative proof it was not made. */
        NOT_FOUND
    }

    class ProviderTimeoutException extends RuntimeException {
        public ProviderTimeoutException(String message) {
            super(message);
        }
    }
}
