package com.merchantcommerce.platform.payment;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.merchantcommerce.platform.payment.api.PaymentSupport;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Payments for the helpdesk. The rules stay in {@link AdminPaymentService} and {@link PaymentReconciliationJob}. */
@Service
class PaymentSupportService implements PaymentSupport {

    private final JdbcClient jdbc;
    private final AdminPaymentService payments;
    private final PaymentOutcomeService outcomes;
    private final PaymentReconciliationJob reconciliation;

    PaymentSupportService(JdbcClient jdbc, AdminPaymentService payments, PaymentOutcomeService outcomes,
                          PaymentReconciliationJob reconciliation) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.outcomes = outcomes;
        this.reconciliation = reconciliation;
    }

    @Override
    public Optional<Payment> latestPaymentOf(UUID customerOrderId) {
        return jdbc.sql("""
                SELECT id, status, amount_paise, created_at, unknown_since FROM payment_attempt
                WHERE customer_order_id = :order ORDER BY created_at DESC LIMIT 1
                """)
            .param("order", customerOrderId)
            .query((rs, i) -> new Payment(rs.getObject("id", UUID.class), rs.getString("status"), rs.getLong("amount_paise"),
                    instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("unknown_since"))))
            .optional();
    }

    @Override
    public void requestCheck(UUID attemptId, UUID actorUserId) {
        payments.requestReconciliation(attemptId, actorUserId);
    }

    @Override
    public void checkNow(UUID attemptId) {
        reconciliation.reconcile(attemptId);
    }

    @Override
    public void stopWaiting(UUID attemptId) {
        outcomes.markUnknown(attemptId);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
