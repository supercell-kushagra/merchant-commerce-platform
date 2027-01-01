package com.merchantcommerce.platform.refund;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.refund.RefundAttemptService.Started;
import com.merchantcommerce.platform.refund.api.RefundSupport;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Refunds for the helpdesk. The rules and limits stay in {@link RefundAttemptService}. */
@Service
class RefundSupportService implements RefundSupport {

    private final JdbcClient jdbc;
    private final RefundAttemptService attempts;
    private final RefundExecutor executor;

    RefundSupportService(JdbcClient jdbc, RefundAttemptService attempts, RefundExecutor executor) {
        this.jdbc = jdbc;
        this.attempts = attempts;
        this.executor = executor;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Refund> refundsOf(UUID customerOrderId) {
        return jdbc.sql("""
                SELECT o.id, o.merchant_order_id, o.trigger_type, o.amount_paise, o.status, o.failed_attempts, o.created_at, o.refunded_at,
                       o.status = 'OUTSTANDING' AND o.failed_attempts > 0 AND NOT EXISTS (
                           SELECT 1 FROM refund_attempt a WHERE a.obligation_id = o.id AND a.status IN ('IN_PROGRESS', 'UNKNOWN')
                       ) AS retry_possible
                FROM refund_obligation o WHERE o.customer_order_id = :order ORDER BY o.created_at
                """)
            .param("order", customerOrderId)
            .query((rs, i) -> new Refund(rs.getObject("id", UUID.class), rs.getObject("merchant_order_id", UUID.class),
                    rs.getString("trigger_type"), rs.getLong("amount_paise"),
                    rs.getString("status").equals("REFUNDED") ? "REFUNDED" : "PENDING", rs.getInt("failed_attempts"),
                    rs.getBoolean("retry_possible"), instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("refunded_at"))))
            .list();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID startRetry(UUID refundId, UUID customerOrderId, UUID actorUserId) {
        boolean partOfOrder = jdbc.sql("SELECT count(*) FROM refund_obligation WHERE id = :id AND customer_order_id = :order")
                .param("id", refundId).param("order", customerOrderId)
                .query(Long.class).single() == 1;
        if (!partOfOrder) {
            throw new NotFoundException("Refund not found");
        }
        try {
            return attempts.startByAdmin(refundId, actorUserId).attemptId();
        } catch (RefundLimitExceededException e) {
            throw new ConflictException(e.getMessage());
        }
    }

    @Override
    public void send(UUID attemptId) {
        executor.send(jdbc.sql("SELECT id, obligation_id, payment_attempt_id, amount_paise FROM refund_attempt WHERE id = :id")
            .param("id", attemptId)
            .query((rs, i) -> new Started(rs.getObject("id", UUID.class), rs.getObject("obligation_id", UUID.class),
                    rs.getObject("payment_attempt_id", UUID.class), rs.getLong("amount_paise")))
            .single());
    }

    @Override
    @Transactional
    public void stopAutomaticAttempts(UUID refundId) {
        attempts.escalateNow(refundId);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
