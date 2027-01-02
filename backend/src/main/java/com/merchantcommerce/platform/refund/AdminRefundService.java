package com.merchantcommerce.platform.refund;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.refund.api.RefundMonitoring;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What administrators see and do about refunds (PRD section 6): investigate, request reconciliation
 * and retry EXISTING obligations within the same limits. There is deliberately no way to create a
 * refund, change its amount or close an obligation without the money going back: those operations
 * do not exist (PRD open question 9 is still open, so nothing may close one but success).
 */
@Service
class AdminRefundService implements RefundMonitoring {

    record AttemptView(UUID id, String status, long amountPaise, boolean byAdmin, String failureReason,
                       Instant createdAt, Instant completedAt, Instant unknownSince, Instant nextCheckAt) {
    }

    record ObligationView(UUID id, String triggerType, UUID customerOrderId, UUID merchantOrderId, UUID paymentAttemptId,
                          long amountPaise, String status, int failedAttempts, Instant nextAttemptAt, Instant escalatedAt,
                          Instant createdAt, Instant refundedAt, List<AttemptView> attempts) {
    }

    private final JdbcClient jdbc;

    AdminRefundService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The support demo prepares a failed refund for every visitor. In these lists, they would hide the real ones. */
    private static final String NOT_A_SAMPLE = "NOT o.sample";

    /** Outstanding obligations that have failed, are escalated or have an UNKNOWN attempt. */
    private static final String NEEDS_ATTENTION = """
            o.status = 'OUTSTANDING' AND (o.escalated_at IS NOT NULL OR o.failed_attempts > 0
                OR EXISTS (SELECT 1 FROM refund_attempt a WHERE a.obligation_id = o.id AND a.status = 'UNKNOWN'))
            """;

    @Transactional(readOnly = true)
    List<ObligationView> needingAttention() {
        return list(NOT_A_SAMPLE + " AND " + NEEDS_ATTENTION, Map.of());
    }

    @Override
    @Transactional(readOnly = true)
    public RefundHealth health() {
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE o.status = 'OUTSTANDING') AS outstanding,
                       count(*) FILTER (WHERE %s) AS attention,
                       COALESCE(sum(o.amount_paise) FILTER (WHERE o.status = 'REFUNDED'), 0) AS refunded
                FROM refund_obligation o WHERE %s
                """.formatted(NEEDS_ATTENTION, NOT_A_SAMPLE))
            .query((rs, i) -> new RefundHealth(rs.getLong("outstanding"), rs.getLong("attention"), rs.getLong("refunded")))
            .single();
    }

    @Transactional(readOnly = true)
    List<ObligationView> byStatus(String status) {
        return list(NOT_A_SAMPLE + " AND o.status = :status", Map.of("status", status));
    }

    @Transactional(readOnly = true)
    ObligationView get(UUID obligationId) {
        List<ObligationView> found = list("o.id = :id", Map.of("id", obligationId));
        if (found.isEmpty()) {
            throw new NotFoundException("Refund obligation not found");
        }
        return found.getFirst();
    }

    /** {@code where} is one of the fixed conditions above, never user input. */
    private List<ObligationView> list(String where, Map<String, Object> params) {
        record Row(UUID id, String trigger, UUID order, UUID merchantOrder, UUID payment, long amount, String status,
                   int failed, Instant next, Instant escalated, Instant created, Instant refunded) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT o.id, o.trigger_type, o.customer_order_id, o.merchant_order_id, o.payment_attempt_id, o.amount_paise,
                       o.status, o.failed_attempts, o.next_attempt_at, o.escalated_at, o.created_at, o.refunded_at
                FROM refund_obligation o WHERE %s ORDER BY o.created_at DESC LIMIT 100
                """.formatted(where))
            .params(params)
            .query((rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getString("trigger_type"),
                    rs.getObject("customer_order_id", UUID.class), rs.getObject("merchant_order_id", UUID.class),
                    rs.getObject("payment_attempt_id", UUID.class), rs.getLong("amount_paise"), rs.getString("status"),
                    rs.getInt("failed_attempts"), instant(rs.getTimestamp("next_attempt_at")),
                    instant(rs.getTimestamp("escalated_at")), instant(rs.getTimestamp("created_at")),
                    instant(rs.getTimestamp("refunded_at"))))
            .list();
        Map<UUID, List<AttemptView>> attempts = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            jdbc.sql("""
                    SELECT id, obligation_id, status, amount_paise, requested_by, failure_reason, created_at, completed_at,
                           unknown_since, next_check_at
                    FROM refund_attempt WHERE obligation_id IN (:ids) ORDER BY created_at
                    """)
                .param("ids", rows.stream().map(Row::id).toList())
                .query((rs, i) -> attempts.computeIfAbsent(rs.getObject("obligation_id", UUID.class), k -> new ArrayList<>())
                        .add(new AttemptView(rs.getObject("id", UUID.class), rs.getString("status"), rs.getLong("amount_paise"),
                                rs.getObject("requested_by") != null, rs.getString("failure_reason"),
                                instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("completed_at")),
                                instant(rs.getTimestamp("unknown_since")), instant(rs.getTimestamp("next_check_at")))))
                .list();
        }
        return rows.stream()
                .map(r -> new ObligationView(r.id(), r.trigger(), r.order(), r.merchantOrder(), r.payment(), r.amount(),
                        r.status(), r.failed(), r.next(), r.escalated(), r.created(), r.refunded(),
                        attempts.getOrDefault(r.id(), List.of())))
                .toList();
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
