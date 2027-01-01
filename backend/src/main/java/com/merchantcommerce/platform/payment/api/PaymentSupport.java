package com.merchantcommerce.platform.payment.api;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** What the helpdesk module may see and do with payments. It can never decide how a payment ended. */
public interface PaymentSupport {

    record Payment(UUID attemptId, String status, long amountPaise, Instant createdAt, Instant unknownSince) {
    }

    /** The latest attempt to pay for this order, if there was one. */
    Optional<Payment> latestPaymentOf(UUID customerOrderId);

    /** Asks for the next check with the provider to happen now. 409 unless the payment is UNKNOWN. */
    void requestCheck(UUID attemptId, UUID actorUserId);

    /** Asks the provider right away and applies its answer, instead of waiting for its message (sample orders). */
    void checkNow(UUID attemptId);

    /** Treats a running payment as UNKNOWN now, instead of after the normal minute of waiting (sample orders). */
    void stopWaiting(UUID attemptId);
}
