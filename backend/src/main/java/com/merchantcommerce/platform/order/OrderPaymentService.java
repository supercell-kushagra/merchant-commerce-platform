package com.merchantcommerce.platform.order;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.order.api.OrderEvents;
import com.merchantcommerce.platform.order.api.OrderPayments;
import com.merchantcommerce.platform.order.api.PaymentGate;
import com.merchantcommerce.platform.outbox.api.Outbox;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderPaymentService implements OrderPayments {

    private final JdbcClient jdbc;
    private final StockLedger stock;
    private final Clock clock;
    private final Duration retryWindow;
    private final Duration merchantDecisionWindow;
    private final Outbox outbox;

    OrderPaymentService(JdbcClient jdbc, StockLedger stock, Clock clock, Outbox outbox,
                        @Value("${app.payments.retry-window:PT15M}") Duration retryWindow,
                        @Value("${app.orders.merchant-decision-window:PT24H}") Duration merchantDecisionWindow) {
        this.jdbc = jdbc;
        this.stock = stock;
        this.clock = clock;
        this.retryWindow = retryWindow;
        this.merchantDecisionWindow = merchantDecisionWindow;
        this.outbox = outbox;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentGate lockForPayment(UUID orderId, UUID customerUserId) {
        record Row(String status, String attemptStatus, long total, Timestamp expiresAt) {
        }
        Row row = jdbc.sql("""
                SELECT status, current_attempt_status, total_paise, expires_at FROM order_customer_order
                WHERE id = :id AND customer_user_id = :customer FOR UPDATE
                """)
            .param("id", orderId).param("customer", customerUserId)
            .query((rs, i) -> new Row(rs.getString("status"), rs.getString("current_attempt_status"),
                    rs.getLong("total_paise"), rs.getTimestamp("expires_at")))
            .optional()
            .orElseThrow(() -> new NotFoundException("Order not found"));
        Map<UUID, Integer> quantities = new TreeMap<>();
        jdbc.sql("""
                SELECT l.product_id, l.quantity FROM order_line l
                JOIN order_merchant_order m ON m.id = l.merchant_order_id
                WHERE m.customer_order_id = :id
                """)
            .param("id", orderId)
            .query((rs, i) -> quantities.put(rs.getObject("product_id", UUID.class), rs.getInt("quantity")))
            .list();
        return new PaymentGate(orderId, row.status(), row.attemptStatus(), row.total(),
                row.expiresAt() == null ? null : row.expiresAt().toInstant(), quantities);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForOutcome(UUID orderId) {
        jdbc.sql("SELECT id FROM order_customer_order WHERE id = :id FOR UPDATE")
            .param("id", orderId)
            .query(UUID.class).optional()
            .orElseThrow(() -> new IllegalStateException("Payment attempt refers to a missing order " + orderId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void attemptStarted(UUID orderId, UUID attemptId) {
        jdbc.sql("""
                UPDATE order_customer_order
                SET current_attempt_id = :attempt, current_attempt_status = 'IN_PROGRESS', expires_at = NULL, updated_at = :now
                WHERE id = :id AND status = 'PENDING_PAYMENT'
                """)
            .param("attempt", attemptId).param("now", now()).param("id", orderId)
            .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void attemptUnknown(UUID orderId, UUID attemptId) {
        jdbc.sql("""
                UPDATE order_customer_order SET current_attempt_status = 'UNKNOWN', updated_at = :now
                WHERE id = :id AND current_attempt_id = :attempt AND current_attempt_status = 'IN_PROGRESS'
                """)
            .param("now", now()).param("id", orderId).param("attempt", attemptId)
            .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void attemptFailed(UUID orderId, UUID attemptId) {
        stock.releaseForAttempt(attemptId);
        Instant now = clock.instant();
        // PRD: definitive failure opens a 15-minute retry window; the expiry job closes it if no
        // retry has started by then.
        jdbc.sql("""
                UPDATE order_customer_order
                SET current_attempt_status = 'FAILED', expires_at = :deadline, updated_at = :now
                WHERE id = :id AND status = 'PENDING_PAYMENT' AND current_attempt_id = :attempt
                  AND current_attempt_status IN ('IN_PROGRESS', 'UNKNOWN')
                """)
            .param("deadline", Timestamp.from(now.plus(retryWindow))).param("now", Timestamp.from(now))
            .param("id", orderId).param("attempt", attemptId)
            .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean fund(UUID orderId, UUID attemptId) {
        boolean eligible = jdbc.sql("""
                SELECT status = 'PENDING_PAYMENT' AND current_attempt_id = :attempt
                       AND current_attempt_status IN ('IN_PROGRESS', 'UNKNOWN')
                FROM order_customer_order WHERE id = :id
                """)
            .param("attempt", attemptId).param("id", orderId)
            .query(Boolean.class).optional().orElse(false);
        // "Backed by its active reservation" (PRD rule 7): consuming it is part of the check.
        if (!eligible || !stock.consumeForAttempt(attemptId)) {
            return false;
        }
        Instant now = clock.instant();
        jdbc.sql("""
                UPDATE order_customer_order
                SET status = 'PROCESSING', current_attempt_status = 'CAPTURED', funding_attempt_id = :attempt,
                    funded_at = :now, expires_at = NULL, updated_at = :now
                WHERE id = :id
                """)
            .param("attempt", attemptId).param("now", Timestamp.from(now)).param("id", orderId)
            .update();
        // Each merchant gets its own deadline, fixed now (PRD AC16: later config changes don't move it).
        jdbc.sql("""
                UPDATE order_merchant_order SET status = 'PENDING_DECISION', decision_deadline = :deadline, updated_at = :now
                WHERE customer_order_id = :id AND status = 'UNFUNDED'
                """)
            .param("deadline", Timestamp.from(now.plus(merchantDecisionWindow))).param("now", Timestamp.from(now))
            .param("id", orderId)
            .update();
        outbox.append(OrderEvents.TOPIC, OrderEvents.AGGREGATE, orderId, OrderEvents.ORDER_PAID,
                Map.of("customerOrderId", orderId, "fundingAttemptId", attemptId));
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void nonFundingCapture(UUID orderId, UUID attemptId) {
        stock.releaseForAttempt(attemptId);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
