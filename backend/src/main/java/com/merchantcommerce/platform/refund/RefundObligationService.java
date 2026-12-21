package com.merchantcommerce.platform.refund;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import com.merchantcommerce.platform.refund.api.RefundObligations;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class RefundObligationService implements RefundObligations {

    private final JdbcClient jdbc;
    private final Clock clock;

    RefundObligationService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The unique (trigger_type, trigger_id) key makes a repeat a no-op, even under concurrency. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean openForNonFundingCapture(UUID paymentAttemptId, UUID customerOrderId, long amountPaise) {
        return jdbc.sql("""
                INSERT INTO refund_obligation (id, trigger_type, trigger_id, payment_attempt_id, customer_order_id, amount_paise, status, created_at)
                VALUES (:id, 'NON_FUNDING_CAPTURE', :attempt, :attempt, :order, :amount, 'OUTSTANDING', :now)
                ON CONFLICT (trigger_type, trigger_id) DO NOTHING
                """)
            .param("id", UUID.randomUUID()).param("attempt", paymentAttemptId).param("order", customerOrderId)
            .param("amount", amountPaise).param("now", Timestamp.from(clock.instant()))
            .update() == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean openForMerchantOrder(MerchantOrderTrigger trigger, UUID merchantOrderId, UUID customerOrderId,
                                        UUID fundingAttemptId, long amountPaise) {
        // ON CONFLICT with no target: either unique key (trigger, or one-per-merchant-order) makes a repeat a no-op.
        return jdbc.sql("""
                INSERT INTO refund_obligation (id, trigger_type, trigger_id, payment_attempt_id, customer_order_id,
                                               merchant_order_id, amount_paise, status, created_at)
                VALUES (:id, :trigger, :mo, :attempt, :order, :mo, :amount, 'OUTSTANDING', :now)
                ON CONFLICT DO NOTHING
                """)
            .param("id", UUID.randomUUID()).param("trigger", trigger.name()).param("mo", merchantOrderId)
            .param("attempt", fundingAttemptId).param("order", customerOrderId).param("amount", amountPaise)
            .param("now", Timestamp.from(clock.instant()))
            .update() == 1;
    }
}
