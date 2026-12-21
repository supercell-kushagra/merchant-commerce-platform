package com.merchantcommerce.platform.payment;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.audit.api.AuditLog;
import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.payment.api.PaymentMonitoring;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What administrators may do about payments (PRD AC26): look at the ones that need attention, ask for
 * reconciliation now, and escalate. There is deliberately NO "mark as failed": only the provider's
 * authoritative answer may decide that an UNKNOWN payment failed, so the operation does not exist.
 */
@Service
class AdminPaymentService implements PaymentMonitoring {

    record AttentionItem(UUID attemptId, UUID customerOrderId, String status, long amountPaise, Instant createdAt,
                         Instant unknownSince, Instant nextReconcileAt, int reconcileCount, Instant escalatedAt,
                         List<String> alerts) {
    }

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final PaymentOutcomeService outcomes;
    private final Clock clock;

    AdminPaymentService(JdbcClient jdbc, AuditLog audit, PaymentOutcomeService outcomes, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.outcomes = outcomes;
        this.clock = clock;
    }

    /** UNKNOWN attempts, and any attempt with an alert (non-funding capture, escalation). */
    @Transactional(readOnly = true)
    List<AttentionItem> needingAttention() {
        return jdbc.sql("""
                SELECT a.id, a.customer_order_id, a.status, a.amount_paise, a.created_at, a.unknown_since,
                       a.next_reconcile_at, a.reconcile_count, a.escalated_at,
                       COALESCE(ARRAY_AGG(al.kind ORDER BY al.kind) FILTER (WHERE al.kind IS NOT NULL), '{}') AS alerts
                FROM payment_attempt a LEFT JOIN payment_alert al ON al.payment_attempt_id = a.id
                WHERE a.status = 'UNKNOWN' OR al.id IS NOT NULL
                GROUP BY a.id
                ORDER BY a.created_at DESC
                LIMIT 100
                """)
            .query((rs, i) -> new AttentionItem(rs.getObject("id", UUID.class), rs.getObject("customer_order_id", UUID.class),
                    rs.getString("status"), rs.getLong("amount_paise"), instant(rs.getTimestamp("created_at")),
                    instant(rs.getTimestamp("unknown_since")), instant(rs.getTimestamp("next_reconcile_at")),
                    rs.getInt("reconcile_count"), instant(rs.getTimestamp("escalated_at")),
                    List.of((String[]) rs.getArray("alerts").getArray())))
            .list();
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentHealth health() {
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE a.status = 'UNKNOWN') AS unknown,
                       count(*) FILTER (WHERE a.status = 'UNKNOWN'
                                        OR EXISTS (SELECT 1 FROM payment_alert al WHERE al.payment_attempt_id = a.id)) AS attention
                FROM payment_attempt a
                """)
            .query((rs, i) -> new PaymentHealth(rs.getLong("unknown"), rs.getLong("attention")))
            .single();
    }

    /** Moves the next reconciliation to now. It asks the provider; it does not decide anything itself. */
    @Transactional
    void requestReconciliation(UUID attemptId, UUID adminUserId) {
        String status = jdbc.sql("SELECT status FROM payment_attempt WHERE id = :id FOR UPDATE")
                .param("id", attemptId).query(String.class).optional()
                .orElseThrow(() -> new NotFoundException("Payment attempt not found"));
        if (!status.equals("UNKNOWN")) {
            throw new ConflictException("Only UNKNOWN payments need reconciliation; this one is " + status);
        }
        jdbc.sql("UPDATE payment_attempt SET next_reconcile_at = :now WHERE id = :id")
            .param("now", Timestamp.from(clock.instant())).param("id", attemptId).update();
        audit.recordAdminAction(adminUserId, "PAYMENT_RECONCILIATION_REQUESTED", "PAYMENT_ATTEMPT", attemptId);
    }

    @Transactional
    void escalate(UUID attemptId, UUID adminUserId) {
        String status = jdbc.sql("SELECT status FROM payment_attempt WHERE id = :id")
                .param("id", attemptId).query(String.class).optional()
                .orElseThrow(() -> new NotFoundException("Payment attempt not found"));
        if (!status.equals("UNKNOWN")) {
            throw new ConflictException("Only UNKNOWN payments can be escalated; this one is " + status);
        }
        if (outcomes.escalate(attemptId)) {
            audit.recordAdminAction(adminUserId, "PAYMENT_ESCALATED", "PAYMENT_ATTEMPT", attemptId);
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
