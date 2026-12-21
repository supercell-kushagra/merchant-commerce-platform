package com.merchantcommerce.platform.payment;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.merchantcommerce.platform.common.retry.Backoff;
import com.merchantcommerce.platform.order.api.OrderPayments;
import com.merchantcommerce.platform.refund.api.RefundObligations;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction T3 in ARCHITECTURE §5: applying what we learn about an attempt, from a webhook or from
 * reconciliation. Every change locks the customer order FIRST, then the attempt (the same order as
 * attempt start and expiry), so these operations queue up instead of deadlocking, and each re-checks
 * the state after getting its locks.
 */
@Service
class PaymentOutcomeService {

    private static final Logger log = LoggerFactory.getLogger(PaymentOutcomeService.class);

    enum Outcome { CAPTURED, FAILED }

    private record Attempt(UUID id, UUID orderId, String status, long amountPaise) {
    }

    private final JdbcClient jdbc;
    private final OrderPayments orders;
    private final RefundObligations refunds;
    private final Clock clock;
    private final Duration reconcileBase;
    private final Duration reconcileCap;

    PaymentOutcomeService(JdbcClient jdbc, OrderPayments orders, RefundObligations refunds, Clock clock,
                          @Value("${app.payments.reconcile-backoff-base:PT10S}") Duration reconcileBase,
                          @Value("${app.payments.reconcile-backoff-cap:PT10M}") Duration reconcileCap) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.refunds = refunds;
        this.clock = clock;
        this.reconcileBase = reconcileBase;
        this.reconcileCap = reconcileCap;
    }

    /**
     * A verified provider webhook. The event ID goes into the inbox first: if it is already there,
     * this is a redelivery and nothing else happens (PRD AC11). The insert and the effect commit
     * together, so an event is never "recorded but not applied" or the reverse.
     *
     * @return false for a duplicate event
     */
    @Transactional
    boolean recordWebhook(String eventId, UUID attemptId, Outcome outcome, String payload) {
        int inserted = jdbc.sql("""
                INSERT INTO payment_webhook_event (provider_event_id, payment_attempt_id, event_type, payload, received_at)
                VALUES (:eventId, :attemptId, :type, :payload, :now)
                ON CONFLICT (provider_event_id) DO NOTHING
                """)
            .param("eventId", eventId).param("attemptId", attemptId).param("type", outcome.name())
            .param("payload", payload).param("now", Timestamp.from(clock.instant()))
            .update();
        if (inserted == 0) {
            return false;
        }
        apply(attemptId, outcome);
        return true;
    }

    /** An authoritative answer from reconciliation. */
    @Transactional
    void applyReconciled(UUID attemptId, Outcome outcome) {
        apply(attemptId, outcome);
    }

    private void apply(UUID attemptId, Outcome outcome) {
        Optional<Attempt> found = lock(attemptId);
        if (found.isEmpty()) {
            log.warn("Provider reported {} for unknown payment attempt {}", outcome, attemptId);
            return;
        }
        Attempt attempt = found.get();
        if (outcome == Outcome.CAPTURED) {
            applyCapture(attempt);
        } else {
            applyFailure(attempt);
        }
    }

    /**
     * PRD rule 7. A capture is final. The first capture that is still eligible funds the order;
     * every other capture is "non-funding": it never activates merchant orders or consumes stock,
     * and it creates exactly one full refund obligation and one admin alert.
     */
    private void applyCapture(Attempt attempt) {
        if (attempt.status().equals("CAPTURED")) {
            return; // already applied (a second event for the same capture)
        }
        Instant now = clock.instant();
        boolean wasRunning = attempt.status().equals("IN_PROGRESS") || attempt.status().equals("UNKNOWN");
        boolean funded = wasRunning && orders.fund(attempt.orderId(), attempt.id());
        jdbc.sql("""
                UPDATE payment_attempt SET status = 'CAPTURED', captured_at = :now, funding = :funded,
                       next_reconcile_at = NULL, updated_at = :now
                WHERE id = :id
                """)
            .param("now", Timestamp.from(now)).param("funded", funded).param("id", attempt.id())
            .update();
        if (funded) {
            log.info("Payment attempt {} funded order {}", attempt.id(), attempt.orderId());
            return;
        }
        orders.nonFundingCapture(attempt.orderId(), attempt.id());
        refunds.openForNonFundingCapture(attempt.id(), attempt.orderId(), attempt.amountPaise());
        alert("NON_FUNDING_CAPTURE", attempt.id());
        log.warn("Non-funding capture on attempt {} (order {}): refund obligation and alert created",
                attempt.id(), attempt.orderId());
    }

    /** PRD rule 10, 11: definitive failure releases stock once; it can never undo a capture. */
    private void applyFailure(Attempt attempt) {
        if (attempt.status().equals("CAPTURED") || attempt.status().equals("FAILED")) {
            return; // out of order or repeated: a capture is final, a failure already applied
        }
        jdbc.sql("UPDATE payment_attempt SET status = 'FAILED', next_reconcile_at = NULL, updated_at = :now WHERE id = :id")
            .param("now", Timestamp.from(clock.instant())).param("id", attempt.id())
            .update();
        orders.attemptFailed(attempt.orderId(), attempt.id());
    }

    /**
     * PRD rule 8: no answer is not a failure. The attempt becomes UNKNOWN, keeps its reservation, and
     * reconciliation will ask the provider.
     */
    @Transactional
    void markUnknown(UUID attemptId) {
        lock(attemptId).filter(a -> a.status().equals("IN_PROGRESS")).ifPresent(attempt -> {
            Instant now = clock.instant();
            jdbc.sql("""
                    UPDATE payment_attempt SET status = 'UNKNOWN', unknown_since = :now, next_reconcile_at = :next, updated_at = :now
                    WHERE id = :id
                    """)
                .param("now", Timestamp.from(now))
                .param("next", Timestamp.from(now.plus(Backoff.next(0, reconcileBase, reconcileCap, ThreadLocalRandom.current()))))
                .param("id", attemptId)
                .update();
            orders.attemptUnknown(attempt.orderId(), attemptId);
        });
    }

    /** The provider had no final answer yet: try again later, waiting longer each time. */
    @Transactional
    void reconcileLater(UUID attemptId) {
        lock(attemptId).filter(a -> a.status().equals("UNKNOWN")).ifPresent(attempt -> {
            int tries = jdbc.sql("SELECT reconcile_count FROM payment_attempt WHERE id = :id")
                    .param("id", attemptId).query(Integer.class).single() + 1;
            jdbc.sql("UPDATE payment_attempt SET reconcile_count = :tries, next_reconcile_at = :next WHERE id = :id")
                .param("tries", tries)
                .param("next", Timestamp.from(clock.instant().plus(Backoff.next(tries, reconcileBase, reconcileCap, ThreadLocalRandom.current()))))
                .param("id", attemptId)
                .update();
        });
    }

    /** PRD: an UNKNOWN that lasts too long is escalated to administrators. Inventory stays reserved. */
    @Transactional
    boolean escalate(UUID attemptId) {
        return lock(attemptId)
                .filter(a -> a.status().equals("UNKNOWN"))
                .map(a -> {
                    int updated = jdbc.sql("UPDATE payment_attempt SET escalated_at = :now WHERE id = :id AND escalated_at IS NULL")
                            .param("now", Timestamp.from(clock.instant())).param("id", attemptId)
                            .update();
                    if (updated == 1) {
                        alert("UNKNOWN_ESCALATED", attemptId);
                    }
                    return updated == 1;
                })
                .orElse(false);
    }

    @Transactional(readOnly = true)
    List<UUID> staleInProgress(Duration olderThan, int limit) {
        return jdbc.sql("""
                SELECT id FROM payment_attempt WHERE status = 'IN_PROGRESS' AND created_at <= :cutoff
                ORDER BY created_at LIMIT :limit
                """)
            .param("cutoff", Timestamp.from(clock.instant().minus(olderThan))).param("limit", limit)
            .query(UUID.class).list();
    }

    @Transactional(readOnly = true)
    List<UUID> dueForReconciliation(int limit) {
        return jdbc.sql("""
                SELECT id FROM payment_attempt WHERE status = 'UNKNOWN' AND next_reconcile_at <= :now
                ORDER BY next_reconcile_at LIMIT :limit
                """)
            .param("now", Timestamp.from(clock.instant())).param("limit", limit)
            .query(UUID.class).list();
    }

    @Transactional(readOnly = true)
    List<UUID> dueForEscalation(Duration unknownFor, int limit) {
        return jdbc.sql("""
                SELECT id FROM payment_attempt
                WHERE status = 'UNKNOWN' AND escalated_at IS NULL AND unknown_since <= :cutoff
                ORDER BY unknown_since LIMIT :limit
                """)
            .param("cutoff", Timestamp.from(clock.instant().minus(unknownFor))).param("limit", limit)
            .query(UUID.class).list();
    }

    /** Order row first, then the attempt row: the one lock order used by every payment operation. */
    private Optional<Attempt> lock(UUID attemptId) {
        Optional<UUID> orderId = jdbc.sql("SELECT customer_order_id FROM payment_attempt WHERE id = :id")
                .param("id", attemptId).query(UUID.class).optional();
        if (orderId.isEmpty()) {
            return Optional.empty();
        }
        orders.lockForOutcome(orderId.get());
        return jdbc.sql("SELECT id, customer_order_id, status, amount_paise FROM payment_attempt WHERE id = :id FOR UPDATE")
                .param("id", attemptId)
                .query((rs, i) -> new Attempt(rs.getObject("id", UUID.class), rs.getObject("customer_order_id", UUID.class),
                        rs.getString("status"), rs.getLong("amount_paise")))
                .optional();
    }

    private void alert(String kind, UUID attemptId) {
        jdbc.sql("""
                INSERT INTO payment_alert (id, kind, payment_attempt_id, created_at) VALUES (:id, :kind, :attempt, :now)
                ON CONFLICT (kind, payment_attempt_id) DO NOTHING
                """)
            .param("id", UUID.randomUUID()).param("kind", kind).param("attempt", attemptId)
            .param("now", Timestamp.from(clock.instant()))
            .update();
    }
}
