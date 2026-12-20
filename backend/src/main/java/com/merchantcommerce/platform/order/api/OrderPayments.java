package com.merchantcommerce.platform.order.api;

import java.util.UUID;

/**
 * How payment-related work changes a customer order. The customer order row is the serialization
 * point for attempt start, expiry and the funding decision (ARCHITECTURE §5): every method here runs
 * inside the caller's transaction and works on the order's row lock, so the first committed change
 * wins and later ones see its result.
 *
 * <p>Lock order everywhere: customer order → payment attempt → stock rows.
 */
public interface OrderPayments {

    /** Locks the customer's order. Another customer's order is "not found" (404). */
    PaymentGate lockForPayment(UUID orderId, UUID customerUserId);

    /** Locks the order before an attempt's outcome is applied. */
    void lockForOutcome(UUID orderId);

    /** An attempt started: no expiry while it runs. */
    void attemptStarted(UUID orderId, UUID attemptId);

    /** No answer from the provider: the attempt keeps its reservation and the order does not expire. */
    void attemptUnknown(UUID orderId, UUID attemptId);

    /**
     * Definitive failure: the attempt's stock is released exactly once and, if it was the order's
     * current attempt, a retry window opens.
     */
    void attemptFailed(UUID orderId, UUID attemptId);

    /**
     * The funding decision for a capture. Funds the order only if it is still unpaid, this is its
     * current attempt, and the attempt's reservation is still ACTIVE; then the reservation is consumed
     * and every merchant order starts waiting for its merchant. Otherwise changes nothing.
     *
     * @return true if this capture funded the order
     */
    boolean fund(UUID orderId, UUID attemptId);

    /** A capture that did not fund: releases any reservation still attached to that attempt. */
    void nonFundingCapture(UUID orderId, UUID attemptId);
}
