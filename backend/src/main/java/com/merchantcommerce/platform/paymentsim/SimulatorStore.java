package com.merchantcommerce.platform.paymentsim;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/** The simulated provider's own database: charges and the webhooks it still has to send. */
@Component
class SimulatorStore {

    record Delivery(UUID id, String body, int tries) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;
    private final Duration callbackDelay;

    SimulatorStore(JdbcClient jdbc, JsonMapper json, Clock clock,
                   @Value("${app.payments.simulator.callback-delay:PT2S}") Duration callbackDelay) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.callbackDelay = callbackDelay;
    }

    /**
     * Idempotent on the attempt ID: a repeated charge request finds the first one and changes nothing.
     *
     * @return the scenario of the charge (new or existing)
     */
    @Transactional
    Scenario charge(UUID attemptId, long amountPaise, Scenario scenario) {
        Instant now = clock.instant();
        String status = switch (scenario) {
            case SUCCESS, TIMEOUT, DUPLICATE_EVENTS, REFUND_FAILS_ONCE, REFUND_TIMEOUT, REFUND_DECLINED -> "CAPTURED";
            case DECLINE -> "FAILED";
            case NO_RESPONSE -> "PENDING";
        };
        int inserted = jdbc.sql("""
                INSERT INTO paymentsim_charge (attempt_id, amount_paise, scenario, status, created_at)
                VALUES (:id, :amount, :scenario, :status, :now)
                ON CONFLICT (attempt_id) DO NOTHING
                """)
            .param("id", attemptId).param("amount", amountPaise).param("scenario", scenario.name())
            .param("status", status).param("now", Timestamp.from(now))
            .update();
        if (inserted == 0) {
            return Scenario.valueOf(jdbc.sql("SELECT scenario FROM paymentsim_charge WHERE attempt_id = :id")
                    .param("id", attemptId).query(String.class).single());
        }
        Instant due = now.plus(callbackDelay);
        switch (scenario) {
            case SUCCESS, REFUND_FAILS_ONCE, REFUND_TIMEOUT, REFUND_DECLINED ->
                    queue(attemptId, "evt_" + UUID.randomUUID(), "payment.captured", due);
            case DECLINE -> queue(attemptId, "evt_" + UUID.randomUUID(), "payment.failed", due);
            case DUPLICATE_EVENTS -> {
                String eventId = "evt_" + UUID.randomUUID();
                queue(attemptId, eventId, "payment.captured", due);
                queue(attemptId, eventId, "payment.captured", due.plusSeconds(1));
                queue(attemptId, "evt_" + UUID.randomUUID(), "payment.failed", due.plusSeconds(2));
            }
            case TIMEOUT, NO_RESPONSE -> {
                // no webhook: the platform has to find out by asking (reconciliation)
            }
        }
        return scenario;
    }

    @Transactional(readOnly = true)
    Optional<String> status(UUID attemptId) {
        return jdbc.sql("SELECT status FROM paymentsim_charge WHERE attempt_id = :id")
                .param("id", attemptId).query(String.class).optional();
    }

    record RefundOutcome(String status, String reason, boolean timesOut) {
    }

    /**
     * Idempotent on the refund ID: a repeat returns the first answer and refunds nothing more. Like a
     * real provider, it never refunds more than was captured: the charge row is locked while checking.
     */
    @Transactional
    RefundOutcome refund(UUID refundId, UUID chargeAttemptId, long amountPaise) {
        Optional<RefundOutcome> existing = jdbc.sql("SELECT status, reason FROM paymentsim_refund WHERE refund_id = :id")
                .param("id", refundId)
                .query((rs, i) -> new RefundOutcome(rs.getString("status"), rs.getString("reason"), false))
                .optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        record Charge(long amount, String scenario, String status) {
        }
        Optional<Charge> charge = jdbc.sql("SELECT amount_paise, scenario, status FROM paymentsim_charge WHERE attempt_id = :id FOR UPDATE")
                .param("id", chargeAttemptId)
                .query((rs, i) -> new Charge(rs.getLong("amount_paise"), rs.getString("scenario"), rs.getString("status")))
                .optional();
        long refundsSoFar = jdbc.sql("SELECT count(*) FROM paymentsim_refund WHERE attempt_id = :id")
                .param("id", chargeAttemptId).query(Long.class).single();
        long refunded = jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM paymentsim_refund WHERE attempt_id = :id AND status = 'SUCCEEDED'")
                .param("id", chargeAttemptId).query(Long.class).single();
        RefundOutcome outcome;
        if (charge.isEmpty() || !charge.get().status().equals("CAPTURED")) {
            outcome = new RefundOutcome("FAILED", "No captured payment to refund", false);
        } else if (refunded + amountPaise > charge.get().amount()) {
            outcome = new RefundOutcome("FAILED", "Refund exceeds the captured amount", false);
        } else {
            outcome = switch (Scenario.valueOf(charge.get().scenario())) {
                case REFUND_DECLINED -> new RefundOutcome("FAILED", "Refund declined by the card issuer", false);
                case REFUND_FAILS_ONCE -> refundsSoFar == 0
                        ? new RefundOutcome("FAILED", "Temporary failure at the provider", false)
                        : new RefundOutcome("SUCCEEDED", null, false);
                case REFUND_TIMEOUT -> new RefundOutcome("SUCCEEDED", null, refundsSoFar == 0);
                default -> new RefundOutcome("SUCCEEDED", null, false);
            };
        }
        jdbc.sql("""
                INSERT INTO paymentsim_refund (refund_id, attempt_id, amount_paise, status, reason, created_at)
                VALUES (:id, :charge, :amount, :status, :reason, :now)
                """)
            .param("id", refundId).param("charge", chargeAttemptId).param("amount", amountPaise)
            .param("status", outcome.status()).param("reason", outcome.reason(), java.sql.Types.VARCHAR)
            .param("now", Timestamp.from(clock.instant()))
            .update();
        return outcome;
    }

    @Transactional(readOnly = true)
    Optional<String> refundStatus(UUID refundId) {
        return jdbc.sql("SELECT status FROM paymentsim_refund WHERE refund_id = :id")
                .param("id", refundId).query(String.class).optional();
    }

    @Transactional(readOnly = true)
    List<Delivery> dueDeliveries(int limit) {
        return jdbc.sql("""
                SELECT id, body, tries FROM paymentsim_delivery
                WHERE delivered_at IS NULL AND due_at <= :now ORDER BY due_at LIMIT :limit
                """)
            .param("now", Timestamp.from(clock.instant())).param("limit", limit)
            .query((rs, i) -> new Delivery(rs.getObject("id", UUID.class), rs.getString("body"), rs.getInt("tries")))
            .list();
    }

    @Transactional
    void delivered(UUID deliveryId) {
        jdbc.sql("UPDATE paymentsim_delivery SET delivered_at = :now, tries = tries + 1 WHERE id = :id")
            .param("now", Timestamp.from(clock.instant())).param("id", deliveryId).update();
    }

    /** Like real providers: keep retrying, waiting longer each time (2s, 4s, 8s ... at most 5 minutes). */
    @Transactional
    void retryLater(UUID deliveryId, int tries) {
        long seconds = Math.min(300, 1L << Math.min(tries + 1, 9));
        jdbc.sql("UPDATE paymentsim_delivery SET tries = tries + 1, due_at = :due WHERE id = :id")
            .param("due", Timestamp.from(clock.instant().plusSeconds(seconds))).param("id", deliveryId).update();
    }

    private void queue(UUID attemptId, String eventId, String type, Instant due) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventId", eventId);
        event.put("attemptId", attemptId.toString());
        event.put("type", type);
        jdbc.sql("""
                INSERT INTO paymentsim_delivery (id, attempt_id, event_id, body, due_at)
                VALUES (:id, :attempt, :eventId, :body, :due)
                """)
            .param("id", UUID.randomUUID()).param("attempt", attemptId).param("eventId", eventId)
            .param("body", json.writeValueAsString(event)).param("due", Timestamp.from(due))
            .update();
    }
}
