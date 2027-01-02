package com.merchantcommerce.platform.refund;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.merchantcommerce.platform.outbox.api.Outbox;
import com.merchantcommerce.platform.refund.api.RefundEvents;
import com.merchantcommerce.platform.refund.api.RefundObligations;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Opens obligations inside the triggering module's transaction (payment T3, order T5). Paying them
 * back happens later and separately (RefundAttemptService), so a slow or failing provider never holds
 * up a merchant's rejection or a webhook.
 */
@Service
class RefundObligationService implements RefundObligations {

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final Clock clock;

    RefundObligationService(JdbcClient jdbc, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** The unique (trigger_type, trigger_id) key makes a repeat a no-op, even under concurrency. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean openForNonFundingCapture(UUID paymentAttemptId, UUID customerOrderId, long amountPaise) {
        openCapacity(paymentAttemptId, amountPaise);
        UUID obligationId = UUID.randomUUID();
        boolean created = jdbc.sql("""
                INSERT INTO refund_obligation (id, trigger_type, trigger_id, payment_attempt_id, customer_order_id, amount_paise,
                                               status, created_at, next_attempt_at)
                VALUES (:id, 'NON_FUNDING_CAPTURE', :attempt, :attempt, :order, :amount, 'OUTSTANDING', :now, :now)
                ON CONFLICT (trigger_type, trigger_id) DO NOTHING
                """)
            .param("id", obligationId).param("attempt", paymentAttemptId).param("order", customerOrderId)
            .param("amount", amountPaise).param("now", Timestamp.from(clock.instant()))
            .update() == 1;
        if (created) {
            opened(obligationId, "NON_FUNDING_CAPTURE", customerOrderId, null, amountPaise);
        }
        return created;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean openForMerchantOrder(MerchantOrderTrigger trigger, UUID merchantOrderId, UUID customerOrderId,
                                        UUID fundingAttemptId, long amountPaise, long fundingCapturePaise, boolean sample) {
        if (amountPaise > fundingCapturePaise) {
            throw new IllegalArgumentException("A merchant order's allocation cannot exceed what its payment captured");
        }
        openCapacity(fundingAttemptId, fundingCapturePaise);
        // ON CONFLICT with no target: either unique key (trigger, or one-per-merchant-order) makes a repeat a no-op.
        UUID obligationId = UUID.randomUUID();
        boolean created = jdbc.sql("""
                INSERT INTO refund_obligation (id, trigger_type, trigger_id, payment_attempt_id, customer_order_id,
                                               merchant_order_id, amount_paise, status, created_at, next_attempt_at, sample)
                VALUES (:id, :trigger, :mo, :attempt, :order, :mo, :amount, 'OUTSTANDING', :now, :now, :sample)
                ON CONFLICT DO NOTHING
                """)
            .param("id", obligationId).param("trigger", trigger.name()).param("mo", merchantOrderId)
            .param("attempt", fundingAttemptId).param("order", customerOrderId).param("amount", amountPaise)
            .param("now", Timestamp.from(clock.instant())).param("sample", sample)
            .update() == 1;
        if (created) {
            opened(obligationId, trigger.name(), customerOrderId, merchantOrderId, amountPaise);
        }
        return created;
    }

    /** Only when this call created it: a repeated trigger publishes nothing. */
    private void opened(UUID obligationId, String trigger, UUID customerOrderId, UUID merchantOrderId, long amountPaise) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("obligationId", obligationId);
        payload.put("customerOrderId", customerOrderId);
        payload.put("merchantOrderId", merchantOrderId);
        payload.put("trigger", trigger);
        payload.put("amountPaise", amountPaise);
        outbox.append(RefundEvents.TOPIC, RefundEvents.AGGREGATE, obligationId, RefundEvents.OBLIGATION_OPENED, payload);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RefundSummary> forCustomerOrder(UUID customerOrderId) {
        return jdbc.sql("""
                SELECT merchant_order_id, trigger_type, amount_paise, status FROM refund_obligation
                WHERE customer_order_id = :id ORDER BY created_at
                """)
            .param("id", customerOrderId)
            .query((rs, i) -> new RefundSummary(rs.getObject("merchant_order_id", UUID.class), rs.getString("trigger_type"),
                    rs.getLong("amount_paise"), rs.getString("status").equals("REFUNDED") ? "REFUNDED" : "PENDING"))
            .list();
    }

    /** One capacity row per captured payment: the most that may ever be refunded from it. */
    private void openCapacity(UUID paymentAttemptId, long capturedPaise) {
        jdbc.sql("""
                INSERT INTO refund_capacity (payment_attempt_id, captured_paise) VALUES (:attempt, :captured)
                ON CONFLICT (payment_attempt_id) DO NOTHING
                """)
            .param("attempt", paymentAttemptId).param("captured", capturedPaise)
            .update();
    }
}
