package com.merchantcommerce.platform.order;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;
import com.merchantcommerce.platform.order.MerchantOrderService.Action;
import com.merchantcommerce.platform.order.api.OrderSummary;
import com.merchantcommerce.platform.order.api.OrderSupport;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Reads for the helpdesk, and its one change. The rules stay in {@link MerchantOrderService}. */
@Service
class OrderSupportService implements OrderSupport {

    private final JdbcClient jdbc;
    private final OrderService orders;
    private final MerchantOrderService merchantOrders;
    private final MerchantDirectory merchants;

    OrderSupportService(JdbcClient jdbc, OrderService orders, MerchantOrderService merchantOrders, MerchantDirectory merchants) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.merchantOrders = merchantOrders;
        this.merchants = merchants;
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderSummary> ordersOf(UUID customerUserId) {
        return orders.listForCustomer(customerUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderSummary> ordersWithNumber(UUID customerUserId, String number) {
        return orders.findForCustomer(customerUserId, number);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDetail orderOf(UUID customerOrderId, UUID customerUserId) {
        OrderSummary summary = orders.summaryOf(customerOrderId, customerUserId);
        List<StorePart> withoutNames = jdbc.sql("""
                SELECT id, merchant_id, status, rejection_reason, subtotal_paise, decision_deadline, decided_at, shipped_at,
                       delivered_at, cancelled_at
                FROM order_merchant_order WHERE customer_order_id = :id ORDER BY merchant_id
                """)
            .param("id", customerOrderId)
            .query((rs, i) -> part(rs))
            .list();
        Map<UUID, String> names = merchants.namesOf(withoutNames.stream().map(StorePart::merchantId).toList());
        return new OrderDetail(summary, withoutNames.stream()
                .map(p -> new StorePart(p.id(), p.merchantId(), names.getOrDefault(p.merchantId(), ""), p.status(),
                        p.rejectionReason(), p.subtotalPaise(), p.decisionDeadline(), p.decidedAt(), p.shippedAt(),
                        p.deliveredAt(), p.cancelledAt(), lines(p.id())))
                .toList());
    }

    @Override
    @Transactional
    public void cancel(UUID merchantOrderId, UUID customerUserId, UUID actorUserId) {
        boolean own = jdbc.sql("""
                SELECT count(*) FROM order_merchant_order m JOIN order_customer_order c ON c.id = m.customer_order_id
                WHERE m.id = :id AND c.customer_user_id = :customer
                """)
            .param("id", merchantOrderId).param("customer", customerUserId)
            .query(Long.class).single() == 1;
        if (!own) {
            throw new NotFoundException("Order not found");
        }
        merchantOrders.adminCancel(merchantOrderId, actorUserId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void markAsSample(UUID customerOrderId) {
        jdbc.sql("UPDATE order_customer_order SET sample = TRUE WHERE id = :id").param("id", customerOrderId).update();
    }

    @Override
    @Transactional
    public void actForStore(UUID merchantOrderId, UUID merchantId, UUID actorUserId, StoreAction action) {
        merchantOrders.merchantAction(merchantOrderId, merchantId, actorUserId, Action.valueOf(action.name()));
    }

    private List<Line> lines(UUID merchantOrderId) {
        return jdbc.sql("SELECT product_name, quantity, line_total_paise FROM order_line WHERE merchant_order_id = :id ORDER BY product_name")
            .param("id", merchantOrderId)
            .query((rs, i) -> new Line(rs.getString("product_name"), rs.getInt("quantity"), rs.getLong("line_total_paise")))
            .list();
    }

    private static StorePart part(ResultSet rs) throws SQLException {
        return new StorePart(rs.getObject("id", UUID.class), rs.getObject("merchant_id", UUID.class), null,
                rs.getString("status"), rs.getString("rejection_reason"), rs.getLong("subtotal_paise"),
                instant(rs, "decision_deadline"), instant(rs, "decided_at"), instant(rs, "shipped_at"),
                instant(rs, "delivered_at"), instant(rs, "cancelled_at"), List.of());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
