package com.merchantcommerce.platform.refund.api;

/** Read-only refund figures for the admin dashboard, without the support demo's prepared orders. */
public interface RefundMonitoring {

    /**
     * @param outstanding       obligations not yet refunded
     * @param needingAttention  outstanding obligations that failed, were escalated or have an UNKNOWN
     *                          attempt, the same set as the admin refunds page's default view
     * @param refundedPaise     everything refunded so far
     */
    record RefundHealth(long outstanding, long needingAttention, long refundedPaise) {
    }

    RefundHealth health();
}
