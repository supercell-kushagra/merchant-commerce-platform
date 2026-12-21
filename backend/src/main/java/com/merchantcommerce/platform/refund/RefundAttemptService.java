package com.merchantcommerce.platform.refund;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.merchantcommerce.platform.audit.api.AuditLog;
import com.merchantcommerce.platform.common.retry.Backoff;
import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.outbox.api.Outbox;
import com.merchantcommerce.platform.outbox.api.ProcessedEvents;
import com.merchantcommerce.platform.refund.api.RefundEvents;
import com.merchantcommerce.platform.refund.api.RefundGateway.Result;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database side of paying an obligation back: transactions T6 (start an attempt) and T7 (record
 * its outcome) in ARCHITECTURE §5. The provider is never called from here; {@link RefundExecutor}
 * calls it between these transactions.
 *
 * <p><b>Lock order:</b> obligation → refund attempt → capacity of the captured payment. Starting an
 * attempt locks the obligation (so two starts for one obligation queue up and the second sees the
 * first) and then the payment's capacity (so starts for different obligations on the same payment
 * can't both squeeze under the limit).
 *
 * <p><b>Capacity</b> is reserved when an attempt starts and released only if it definitively fails.
 * A running or UNKNOWN attempt keeps it reserved: the money may already be on its way back (PRD rule 14).
 */
@Service
class RefundAttemptService {

    private static final Logger log = LoggerFactory.getLogger(RefundAttemptService.class);

    /** What the executor needs to call the provider after T6 commits. */
    record Started(UUID attemptId, UUID obligationId, UUID paymentAttemptId, long amountPaise) {
    }

    private record LockedObligation(UUID id, String status, UUID customerOrderId, UUID paymentAttemptId, long amountPaise,
                                    Instant nextAttemptAt, Instant escalatedAt) {
    }

    private record LockedAttempt(UUID id, UUID obligationId, UUID paymentAttemptId, long amountPaise, String status,
                                 int checkCount) {
    }

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Outbox outbox;
    private final ProcessedEvents processed;
    private final Clock clock;
    private final int maxAttempts;
    private final Duration retryBase;
    private final Duration retryCap;
    private final Duration checkBase;
    private final Duration checkCap;

    RefundAttemptService(JdbcClient jdbc, AuditLog audit, Outbox outbox, ProcessedEvents processed, Clock clock,
                         @Value("${app.refunds.max-attempts:5}") int maxAttempts,
                         @Value("${app.refunds.retry-base:PT30S}") Duration retryBase,
                         @Value("${app.refunds.retry-cap:PT30M}") Duration retryCap,
                         @Value("${app.refunds.check-base:PT10S}") Duration checkBase,
                         @Value("${app.refunds.check-cap:PT10M}") Duration checkCap) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.outbox = outbox;
        this.processed = processed;
        this.clock = clock;
        this.maxAttempts = maxAttempts;
        this.retryBase = retryBase;
        this.retryCap = retryCap;
        this.checkBase = checkBase;
        this.checkCap = checkCap;
    }

    // ------------------------------------------------------------------ T6: start

    /**
     * The scheduler's start. Re-checks under the lock that the obligation is still due, so two app
     * instances running the job at once start at most one attempt.
     */
    @Transactional
    Optional<Started> startIfDue(UUID obligationId) {
        return startIfDueLocked(obligationId);
    }

    /**
     * The Kafka consumer's start: records the event as processed in the same transaction, so a
     * redelivered event starts nothing. An over-limit obligation is escalated here rather than thrown,
     * so the event is still recorded and not retried into the dead-letter topic.
     */
    @Transactional
    Optional<Started> startForEvent(String consumer, UUID eventId, UUID obligationId) {
        if (!processed.firstTime(consumer, eventId)) {
            return Optional.empty();
        }
        try {
            return startIfDueLocked(obligationId);
        } catch (RefundLimitExceededException e) {
            log.error("Refund obligation {} would exceed its payment's refund limit: escalated. {}", obligationId, e.getMessage());
            escalate(obligationId, clock.instant());
            return Optional.empty();
        }
    }

    private Optional<Started> startIfDueLocked(UUID obligationId) {
        Optional<LockedObligation> found = lockObligation(obligationId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        LockedObligation obligation = found.get();
        if (!obligation.status().equals("OUTSTANDING") || obligation.escalatedAt() != null
                || obligation.nextAttemptAt().isAfter(clock.instant()) || hasUnresolvedAttempt(obligationId)) {
            return Optional.empty();
        }
        return Optional.of(start(obligation, null));
    }

    /**
     * PRD section 6: an administrator retries an existing obligation, including an escalated one. It
     * gets no extra rights: the same one-at-a-time rule and the same limits apply. Audited.
     */
    @Transactional
    Started startByAdmin(UUID obligationId, UUID adminUserId) {
        LockedObligation obligation = lockObligation(obligationId)
                .orElseThrow(() -> new NotFoundException("Refund obligation not found"));
        if (obligation.status().equals("REFUNDED")) {
            throw new ConflictException("This refund has already been paid");
        }
        if (hasUnresolvedAttempt(obligationId)) {
            throw new ConflictException("A refund attempt for this obligation is still in progress or UNKNOWN");
        }
        Started started = start(obligation, adminUserId);
        audit.recordAdminAction(adminUserId, "REFUND_RETRY_REQUESTED", "REFUND_OBLIGATION", obligationId);
        return started;
    }

    private Started start(LockedObligation obligation, UUID adminUserId) {
        record Capacity(long captured, long committed) {
        }
        Capacity capacity = jdbc.sql("SELECT captured_paise, committed_paise FROM refund_capacity WHERE payment_attempt_id = :id FOR UPDATE")
                .param("id", obligation.paymentAttemptId())
                .query((rs, i) -> new Capacity(rs.getLong("captured_paise"), rs.getLong("committed_paise")))
                .single();
        long captured = capacity.captured();
        long committed = capacity.committed();
        if (committed + obligation.amountPaise() > captured) {
            throw new RefundLimitExceededException("Refunding %d paise would exceed what is left of this payment (%d of %d paise)"
                    .formatted(obligation.amountPaise(), captured - committed, captured));
        }
        UUID attemptId = UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.sql("""
                INSERT INTO refund_attempt (id, obligation_id, payment_attempt_id, amount_paise, status, requested_by, created_at)
                VALUES (:id, :obligation, :payment, :amount, 'IN_PROGRESS', :admin, :now)
                """)
            .param("id", attemptId).param("obligation", obligation.id()).param("payment", obligation.paymentAttemptId())
            .param("amount", obligation.amountPaise()).param("admin", adminUserId, java.sql.Types.OTHER)
            .param("now", Timestamp.from(now))
            .update();
        jdbc.sql("UPDATE refund_capacity SET committed_paise = committed_paise + :amount WHERE payment_attempt_id = :id")
            .param("amount", obligation.amountPaise()).param("id", obligation.paymentAttemptId())
            .update();
        return new Started(attemptId, obligation.id(), obligation.paymentAttemptId(), obligation.amountPaise());
    }

    // ------------------------------------------------------------------ T7: outcome

    /**
     * Applies a definitive answer from the provider. Only a running or UNKNOWN attempt changes: an
     * answer for an attempt that was already resolved (the reply and a reconciliation both arriving,
     * say) is a harmless no-op. A succeeded refund is final.
     *
     * @return true if this call changed the attempt
     */
    @Transactional
    boolean recordResult(UUID attemptId, Result result) {
        Optional<LockedAttempt> found = lockAttempt(attemptId);
        if (found.isEmpty() || !isUnresolved(found.get().status())) {
            return false;
        }
        LockedAttempt attempt = found.get();
        Instant now = clock.instant();
        if (result.succeeded()) {
            jdbc.sql("UPDATE refund_attempt SET status = 'SUCCEEDED', completed_at = :now WHERE id = :id")
                .param("now", Timestamp.from(now)).param("id", attemptId).update();
            jdbc.sql("UPDATE refund_obligation SET status = 'REFUNDED', refunded_at = :now WHERE id = :id")
                .param("now", Timestamp.from(now)).param("id", attempt.obligationId()).update();
            publish(attempt.obligationId(), RefundEvents.REFUNDED, Map.of("refundAttemptId", attemptId));
            return true;
        }
        jdbc.sql("UPDATE refund_attempt SET status = 'FAILED', failure_reason = :reason, completed_at = :now WHERE id = :id")
            .param("reason", truncate(result.failureReason())).param("now", Timestamp.from(now)).param("id", attemptId)
            .update();
        jdbc.sql("UPDATE refund_capacity SET committed_paise = committed_paise - :amount WHERE payment_attempt_id = :id")
            .param("amount", attempt.amountPaise()).param("id", attempt.paymentAttemptId())
            .update();
        int failures = jdbc.sql("""
                UPDATE refund_obligation SET failed_attempts = failed_attempts + 1 WHERE id = :id RETURNING failed_attempts
                """)
            .param("id", attempt.obligationId()).query(Integer.class).single();
        Instant next = now.plus(Backoff.next(failures - 1, retryBase, retryCap, ThreadLocalRandom.current()));
        jdbc.sql("UPDATE refund_obligation SET next_attempt_at = :next WHERE id = :id")
            .param("next", Timestamp.from(next)).param("id", attempt.obligationId()).update();
        publish(attempt.obligationId(), RefundEvents.ATTEMPT_FAILED,
                Map.of("refundAttemptId", attemptId, "failedAttempts", failures, "reason", truncate(result.failureReason())));
        if (failures >= maxAttempts && escalate(attempt.obligationId(), now)) {
            log.warn("Refund obligation {} failed {} times: escalated, no more automatic attempts", attempt.obligationId(), failures);
        }
        return true;
    }

    /** The provider didn't answer: the refund may or may not have happened. Capacity stays reserved. */
    @Transactional
    void markUnknown(UUID attemptId) {
        Optional<LockedAttempt> found = lockAttempt(attemptId);
        if (found.isEmpty() || !found.get().status().equals("IN_PROGRESS")) {
            return;
        }
        Instant now = clock.instant();
        jdbc.sql("UPDATE refund_attempt SET status = 'UNKNOWN', unknown_since = :now, next_check_at = :next WHERE id = :id")
            .param("now", Timestamp.from(now))
            .param("next", Timestamp.from(now.plus(Backoff.next(0, checkBase, checkCap, ThreadLocalRandom.current()))))
            .param("id", attemptId)
            .update();
    }

    /** The provider still couldn't give an answer: ask again later, waiting longer each time. */
    @Transactional
    void checkLater(UUID attemptId) {
        Optional<LockedAttempt> found = lockAttempt(attemptId);
        if (found.isEmpty() || !found.get().status().equals("UNKNOWN")) {
            return;
        }
        int tries = found.get().checkCount() + 1;
        jdbc.sql("UPDATE refund_attempt SET check_count = :tries, next_check_at = :next WHERE id = :id")
            .param("tries", tries)
            .param("next", Timestamp.from(clock.instant().plus(Backoff.next(tries, checkBase, checkCap, ThreadLocalRandom.current()))))
            .param("id", attemptId)
            .update();
    }

    /** Escalated obligations stay OUTSTANDING and visible to admins; only success closes one (PRD rule 14). */
    @Transactional
    boolean escalateIfStillUnknown(UUID obligationId) {
        lockObligation(obligationId);
        return hasUnknownAttempt(obligationId) && escalate(obligationId, clock.instant());
    }

    /** Something that should be impossible (an over-limit refund) must not retry forever unseen. */
    @Transactional
    boolean escalateNow(UUID obligationId) {
        lockObligation(obligationId);
        return escalate(obligationId, clock.instant());
    }

    /** Admin: ask the provider about an UNKNOWN attempt now rather than at its backoff time. Audited. */
    @Transactional
    void requestReconciliation(UUID obligationId, UUID adminUserId) {
        lockObligation(obligationId).orElseThrow(() -> new NotFoundException("Refund obligation not found"));
        int updated = jdbc.sql("UPDATE refund_attempt SET next_check_at = :now WHERE obligation_id = :id AND status = 'UNKNOWN'")
                .param("now", Timestamp.from(clock.instant())).param("id", obligationId)
                .update();
        if (updated == 0) {
            throw new ConflictException("This obligation has no UNKNOWN refund attempt to reconcile");
        }
        audit.recordAdminAction(adminUserId, "REFUND_RECONCILIATION_REQUESTED", "REFUND_OBLIGATION", obligationId);
    }

    // ------------------------------------------------------------------ what the job picks up

    @Transactional(readOnly = true)
    List<UUID> dueObligations(int limit) {
        return jdbc.sql("""
                SELECT o.id FROM refund_obligation o
                WHERE o.status = 'OUTSTANDING' AND o.escalated_at IS NULL AND o.next_attempt_at <= :now
                  AND NOT EXISTS (SELECT 1 FROM refund_attempt a WHERE a.obligation_id = o.id AND a.status IN ('IN_PROGRESS', 'UNKNOWN'))
                ORDER BY o.next_attempt_at LIMIT :limit
                """)
            .param("now", Timestamp.from(clock.instant())).param("limit", limit)
            .query(UUID.class).list();
    }

    /** Started, but no outcome recorded for too long: the process may have died around the provider call. */
    @Transactional(readOnly = true)
    List<UUID> staleInProgress(Duration olderThan, int limit) {
        return jdbc.sql("SELECT id FROM refund_attempt WHERE status = 'IN_PROGRESS' AND created_at < :cutoff ORDER BY created_at LIMIT :limit")
                .param("cutoff", Timestamp.from(clock.instant().minus(olderThan))).param("limit", limit)
                .query(UUID.class).list();
    }

    @Transactional(readOnly = true)
    List<Started> dueForCheck(int limit) {
        return jdbc.sql("""
                SELECT id, obligation_id, payment_attempt_id, amount_paise FROM refund_attempt
                WHERE status = 'UNKNOWN' AND next_check_at <= :now ORDER BY next_check_at LIMIT :limit
                """)
            .param("now", Timestamp.from(clock.instant())).param("limit", limit)
            .query((rs, i) -> new Started(rs.getObject("id", UUID.class), rs.getObject("obligation_id", UUID.class),
                    rs.getObject("payment_attempt_id", UUID.class), rs.getLong("amount_paise")))
            .list();
    }

    @Transactional(readOnly = true)
    List<UUID> dueForUnknownEscalation(Duration unknownFor, int limit) {
        return jdbc.sql("""
                SELECT DISTINCT o.id FROM refund_obligation o JOIN refund_attempt a ON a.obligation_id = o.id
                WHERE a.status = 'UNKNOWN' AND a.unknown_since < :cutoff AND o.escalated_at IS NULL LIMIT :limit
                """)
            .param("cutoff", Timestamp.from(clock.instant().minus(unknownFor))).param("limit", limit)
            .query(UUID.class).list();
    }

    // ------------------------------------------------------------------ helpers

    private Optional<LockedObligation> lockObligation(UUID obligationId) {
        return jdbc.sql("""
                SELECT id, status, customer_order_id, payment_attempt_id, amount_paise, next_attempt_at, escalated_at
                FROM refund_obligation WHERE id = :id FOR UPDATE
                """)
            .param("id", obligationId)
            .query((rs, i) -> new LockedObligation(rs.getObject("id", UUID.class), rs.getString("status"),
                    rs.getObject("customer_order_id", UUID.class), rs.getObject("payment_attempt_id", UUID.class), rs.getLong("amount_paise"),
                    rs.getTimestamp("next_attempt_at").toInstant(),
                    rs.getTimestamp("escalated_at") == null ? null : rs.getTimestamp("escalated_at").toInstant()))
            .optional();
    }

    /** Obligation first, then the attempt: the same order as starting one. */
    private Optional<LockedAttempt> lockAttempt(UUID attemptId) {
        Optional<UUID> obligationId = jdbc.sql("SELECT obligation_id FROM refund_attempt WHERE id = :id")
                .param("id", attemptId).query(UUID.class).optional();
        if (obligationId.isEmpty()) {
            return Optional.empty();
        }
        lockObligation(obligationId.get());
        return jdbc.sql("""
                SELECT id, obligation_id, payment_attempt_id, amount_paise, status, check_count
                FROM refund_attempt WHERE id = :id FOR UPDATE
                """)
            .param("id", attemptId)
            .query((rs, i) -> new LockedAttempt(rs.getObject("id", UUID.class), rs.getObject("obligation_id", UUID.class),
                    rs.getObject("payment_attempt_id", UUID.class), rs.getLong("amount_paise"), rs.getString("status"),
                    rs.getInt("check_count")))
            .optional();
    }

    private boolean hasUnresolvedAttempt(UUID obligationId) {
        return jdbc.sql("SELECT count(*) FROM refund_attempt WHERE obligation_id = :id AND status IN ('IN_PROGRESS', 'UNKNOWN')")
                .param("id", obligationId).query(Long.class).single() > 0;
    }

    private boolean hasUnknownAttempt(UUID obligationId) {
        return jdbc.sql("SELECT count(*) FROM refund_attempt WHERE obligation_id = :id AND status = 'UNKNOWN'")
                .param("id", obligationId).query(Long.class).single() > 0;
    }

    private boolean escalate(UUID obligationId, Instant now) {
        boolean escalated = jdbc.sql("UPDATE refund_obligation SET escalated_at = :now WHERE id = :id AND escalated_at IS NULL AND status = 'OUTSTANDING'")
                .param("now", Timestamp.from(now)).param("id", obligationId)
                .update() == 1;
        if (escalated) {
            publish(obligationId, RefundEvents.ESCALATED, Map.of());
        }
        return escalated;
    }

    /** Every refund event carries the obligation, its order and amount, plus event-specific fields. */
    private void publish(UUID obligationId, String eventType, Map<String, ?> extra) {
        Map<String, Object> payload = jdbc.sql("SELECT customer_order_id, amount_paise FROM refund_obligation WHERE id = :id")
                .param("id", obligationId)
                .query((rs, i) -> {
                    Map<String, Object> base = new LinkedHashMap<>();
                    base.put("obligationId", obligationId);
                    base.put("customerOrderId", rs.getObject("customer_order_id", UUID.class));
                    base.put("amountPaise", rs.getLong("amount_paise"));
                    return base;
                })
                .single();
        payload.putAll(extra);
        outbox.append(RefundEvents.TOPIC, RefundEvents.AGGREGATE, obligationId, eventType, payload);
    }

    private static boolean isUnresolved(String status) {
        return status.equals("IN_PROGRESS") || status.equals("UNKNOWN");
    }

    private static String truncate(String reason) {
        String text = reason == null ? "Refund failed" : reason;
        return text.length() <= 200 ? text : text.substring(0, 200);
    }
}
