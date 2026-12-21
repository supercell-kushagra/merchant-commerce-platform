package com.merchantcommerce.platform.refund.api;

/**
 * Facts the refund module publishes (ARCHITECTURE §6). Keyed by obligation ID; every payload carries
 * {@code obligationId}, {@code customerOrderId} and {@code amountPaise}.
 */
public final class RefundEvents {

    public static final String TOPIC = "refund.obligation.v1";
    public static final String AGGREGATE = "RefundObligation";

    public static final String OBLIGATION_OPENED = "REFUND_OBLIGATION_OPENED";
    public static final String ATTEMPT_FAILED = "REFUND_ATTEMPT_FAILED";
    public static final String REFUNDED = "REFUND_SUCCEEDED";
    public static final String ESCALATED = "REFUND_ESCALATED";

    private RefundEvents() {
    }
}
