package com.merchantcommerce.platform.payment.api;

/** Read-only payment figures for the admin dashboard. */
public interface PaymentMonitoring {

    /**
     * @param unknown           attempts whose outcome is not known yet (being reconciled)
     * @param needingAttention  UNKNOWN attempts plus any attempt with an alert, the same set as
     *                          {@code GET /api/admin/payments/attention}
     */
    record PaymentHealth(long unknown, long needingAttention) {
    }

    PaymentHealth health();
}
