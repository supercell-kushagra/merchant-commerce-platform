package com.merchantcommerce.platform.order;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;
import com.merchantcommerce.platform.order.api.NewOrderLine;
import com.merchantcommerce.platform.order.api.OrderPlacement;
import com.merchantcommerce.platform.order.api.OrderSummary;
import com.merchantcommerce.platform.refund.api.RefundObligations.RefundSummary;
import com.merchantcommerce.platform.refund.api.RefundObligations;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Plain SQL on purpose: every statement that touches an order is visible right here. */
@Service
class OrderService implements OrderPlacement {

    private final JdbcClient jdbc;
    private final MerchantDirectory merchants;
    private final RefundObligations refunds;

    OrderService(JdbcClient jdbc, MerchantDirectory merchants, RefundObligations refunds) {
        this.jdbc = jdbc;
        this.merchants = merchants;
        this.refunds = refunds;
    }

    record LineView(UUID productId, String productName, long unitPricePaise, int quantity, long lineTotalPaise) {
    }

    record MerchantOrderView(UUID id, UUID merchantId, String merchantName, String status, long subtotalPaise,
                             Instant decisionDeadline, List<LineView> lines) {
    }

    record OrderView(OrderSummary summary, List<MerchantOrderView> merchantOrders, List<RefundSummary> refunds) {
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public OrderSummary placePendingPayment(UUID orderId, UUID customerUserId, List<NewOrderLine> lines,
                                            Instant createdAt, Instant expiresAt) {
        // PRD: items for the same merchant form one merchant order.
        Map<UUID, List<NewOrderLine>> byMerchant = lines.stream()
                .collect(Collectors.groupingBy(NewOrderLine::merchantId, TreeMap::new, Collectors.toList()));
        long total = lines.stream().mapToLong(NewOrderLine::lineTotalPaise).sum();
        Timestamp created = Timestamp.from(createdAt);

        jdbc.sql("""
                INSERT INTO order_customer_order (id, customer_user_id, status, total_paise, created_at, expires_at, updated_at)
                VALUES (:id, :customer, 'PENDING_PAYMENT', :total, :created, :expires, :created)
                """)
            .param("id", orderId).param("customer", customerUserId).param("total", total)
            .param("created", created).param("expires", Timestamp.from(expiresAt))
            .update();

        byMerchant.forEach((merchantId, merchantLines) -> {
            UUID merchantOrderId = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO order_merchant_order (id, customer_order_id, merchant_id, status, subtotal_paise, created_at, updated_at)
                    VALUES (:id, :orderId, :merchantId, 'UNFUNDED', :subtotal, :created, :created)
                    """)
                .param("id", merchantOrderId).param("orderId", orderId).param("merchantId", merchantId)
                .param("subtotal", merchantLines.stream().mapToLong(NewOrderLine::lineTotalPaise).sum())
                .param("created", created)
                .update();
            for (NewOrderLine line : merchantLines) {
                jdbc.sql("""
                        INSERT INTO order_line (id, merchant_order_id, product_id, product_name, unit_price_paise, quantity, line_total_paise)
                        VALUES (:id, :mo, :product, :name, :price, :quantity, :total)
                        """)
                    .param("id", UUID.randomUUID()).param("mo", merchantOrderId).param("product", line.productId())
                    .param("name", line.productName()).param("price", line.unitPricePaise())
                    .param("quantity", line.quantity()).param("total", line.lineTotalPaise())
                    .update();
            }
        });
        return new OrderSummary(orderId, "PENDING_PAYMENT", null, total, createdAt, expiresAt);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderSummary summaryOf(UUID orderId, UUID customerUserId) {
        return jdbc.sql("""
                SELECT id, status, current_attempt_status, total_paise, created_at, expires_at FROM order_customer_order
                WHERE id = :id AND customer_user_id = :customer
                """)
            .param("id", orderId).param("customer", customerUserId)
            .query((rs, i) -> summary(rs))
            .optional()
            .orElseThrow(() -> new NotFoundException("Order not found"));
    }

    @Transactional(readOnly = true)
    List<OrderSummary> listForCustomer(UUID customerUserId) {
        return jdbc.sql("""
                SELECT id, status, current_attempt_status, total_paise, created_at, expires_at FROM order_customer_order
                WHERE customer_user_id = :customer ORDER BY created_at DESC LIMIT 50
                """)
            .param("customer", customerUserId)
            .query((rs, i) -> summary(rs))
            .list();
    }

    /** The number is the start of the ID, so two orders of one customer could share it, however unlikely that is. */
    @Transactional(readOnly = true)
    List<OrderSummary> findForCustomer(UUID customerUserId, String number) {
        return jdbc.sql("""
                SELECT id, status, current_attempt_status, total_paise, created_at, expires_at FROM order_customer_order
                WHERE customer_user_id = :customer AND left(CAST(id AS text), 8) = :number ORDER BY created_at DESC
                """)
            .param("customer", customerUserId).param("number", number)
            .query((rs, i) -> summary(rs))
            .list();
    }

    private static OrderSummary summary(ResultSet rs) throws SQLException {
        Timestamp expiresAt = rs.getTimestamp("expires_at");
        return new OrderSummary(rs.getObject("id", UUID.class), rs.getString("status"),
                rs.getString("current_attempt_status"), rs.getLong("total_paise"),
                rs.getTimestamp("created_at").toInstant(), expiresAt == null ? null : expiresAt.toInstant());
    }

    /** Another customer's order is "not found" (404), never "forbidden": its existence is not revealed. */
    @Transactional(readOnly = true)
    OrderView viewForCustomer(UUID orderId, UUID customerUserId) {
        OrderSummary summary = summaryOf(orderId, customerUserId);
        Map<UUID, List<LineView>> lines = new LinkedHashMap<>();
        record MerchantRow(UUID id, UUID merchantId, String status, long subtotalPaise, Instant decisionDeadline) {
        }
        List<MerchantRow> merchantRows = jdbc.sql("""
                SELECT id, merchant_id, status, subtotal_paise, decision_deadline FROM order_merchant_order
                WHERE customer_order_id = :id ORDER BY merchant_id
                """)
            .param("id", orderId)
            .query((rs, i) -> new MerchantRow(rs.getObject("id", UUID.class), rs.getObject("merchant_id", UUID.class),
                    rs.getString("status"), rs.getLong("subtotal_paise"),
                    rs.getTimestamp("decision_deadline") == null ? null : rs.getTimestamp("decision_deadline").toInstant()))
            .list();
        jdbc.sql("""
                SELECT l.merchant_order_id, l.product_id, l.product_name, l.unit_price_paise, l.quantity, l.line_total_paise
                FROM order_line l JOIN order_merchant_order m ON m.id = l.merchant_order_id
                WHERE m.customer_order_id = :id ORDER BY l.product_name
                """)
            .param("id", orderId)
            .query((rs, i) -> lines.computeIfAbsent(rs.getObject("merchant_order_id", UUID.class), k -> new ArrayList<>())
                    .add(new LineView(rs.getObject("product_id", UUID.class), rs.getString("product_name"),
                            rs.getLong("unit_price_paise"), rs.getInt("quantity"), rs.getLong("line_total_paise"))))
            .list();
        Collection<UUID> merchantIds = merchantRows.stream().map(MerchantRow::merchantId).toList();
        Map<UUID, String> names = merchants.namesOf(merchantIds);
        List<MerchantOrderView> merchantOrders = merchantRows.stream()
                .map(r -> new MerchantOrderView(r.id(), r.merchantId(), names.getOrDefault(r.merchantId(), ""),
                        r.status(), r.subtotalPaise(), r.decisionDeadline(), lines.getOrDefault(r.id(), List.of())))
                .toList();
        return new OrderView(summary, merchantOrders, refunds.forCustomerOrder(orderId));
    }
}
