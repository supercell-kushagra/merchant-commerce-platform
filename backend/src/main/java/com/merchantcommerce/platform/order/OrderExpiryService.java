package com.merchantcommerce.platform.order;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.order.api.OrderEvents;
import com.merchantcommerce.platform.outbox.api.Outbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRD AC6: a checkout with no payment attempt expires after 15 minutes. Its reservation is released
 * exactly once, the customer order becomes EXPIRED and its unfunded merchant orders become terminal.
 */
@Service
class OrderExpiryService {

    private final JdbcClient jdbc;
    private final StockLedger stock;
    private final Clock clock;
    private final Outbox outbox;

    OrderExpiryService(JdbcClient jdbc, StockLedger stock, Clock clock, Outbox outbox) {
        this.jdbc = jdbc;
        this.stock = stock;
        this.clock = clock;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true)
    List<UUID> dueOrderIds(int limit) {
        return jdbc.sql("""
                SELECT id FROM order_customer_order
                WHERE status = 'PENDING_PAYMENT' AND expires_at <= :now
                ORDER BY expires_at LIMIT :limit
                """)
            .param("now", Timestamp.from(clock.instant())).param("limit", limit)
            .query(UUID.class).list();
    }

    /**
     * One order, one transaction. The customer order row is the serialization point (ARCHITECTURE §5):
     * it is locked first, then the condition is checked AGAIN, because between finding the order and
     * locking it, something else may have changed it (later: a payment attempt starting). Whoever
     * commits first wins; the loser sees the new state and does nothing.
     *
     * @return true if this call expired the order
     */
    @Transactional
    boolean expire(UUID orderId) {
        Instant now = clock.instant();
        boolean stillDue = jdbc.sql("""
                SELECT status = 'PENDING_PAYMENT' AND expires_at <= :now
                FROM order_customer_order WHERE id = :id FOR UPDATE
                """)
            .param("now", Timestamp.from(now)).param("id", orderId)
            .query(Boolean.class).optional().orElse(false);
        if (!stillDue) {
            return false;
        }
        Timestamp at = Timestamp.from(now);
        jdbc.sql("UPDATE order_customer_order SET status = 'EXPIRED', updated_at = :at WHERE id = :id")
            .param("at", at).param("id", orderId).update();
        jdbc.sql("UPDATE order_merchant_order SET status = 'EXPIRED', updated_at = :at WHERE customer_order_id = :id AND status = 'UNFUNDED'")
            .param("at", at).param("id", orderId).update();
        stock.release(orderId);
        outbox.append(OrderEvents.TOPIC, OrderEvents.AGGREGATE, orderId, OrderEvents.ORDER_EXPIRED,
                Map.of("customerOrderId", orderId));
        return true;
    }
}
