package com.merchantcommerce.platform.order;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import com.merchantcommerce.platform.audit.api.AuditLog;
import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;
import com.merchantcommerce.platform.order.api.OrderEvents;
import com.merchantcommerce.platform.outbox.api.Outbox;
import com.merchantcommerce.platform.refund.api.RefundObligations;
import com.merchantcommerce.platform.refund.api.RefundObligations.MerchantOrderTrigger;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction T5 in ARCHITECTURE §5: everything that happens to a merchant order after payment.
 *
 * <p>Acceptance, rejection, the deadline rejection, shipping and admin cancellation all compete for the
 * same merchant order (PRD AC17, AC22). Each one locks the customer order, then the merchant order
 * (the same lock order as payments), re-reads the state, and either makes its change or answers 409
 * having changed nothing. So exactly one of two racing operations wins, and goods can never be shipped
 * while being cancelled and refunded. Repeating the winning operation is a harmless no-op.
 */
@Service
class MerchantOrderService {

    enum Action { ACCEPT, REJECT, SHIP, DELIVER, CANCEL }

    record MerchantOrderView(UUID id, UUID customerOrderId, UUID merchantId, String merchantName, String status,
                             String rejectionReason, long subtotalPaise, Instant createdAt, Instant decisionDeadline,
                             List<OrderService.LineView> lines) {
    }

    private record Locked(UUID id, UUID customerOrderId, UUID merchantId, String status, long subtotalPaise,
                          Instant decisionDeadline, UUID fundingAttemptId, long fundingCapturePaise, boolean sample) {
    }

    private final JdbcClient jdbc;
    private final StockLedger stock;
    private final RefundObligations refunds;
    private final AuditLog audit;
    private final MerchantDirectory merchants;
    private final Outbox outbox;
    private final Clock clock;

    MerchantOrderService(JdbcClient jdbc, StockLedger stock, RefundObligations refunds, AuditLog audit,
                         MerchantDirectory merchants, Outbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.stock = stock;
        this.refunds = refunds;
        this.audit = audit;
        this.merchants = merchants;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** A merchant acts on one of its own paid orders. Another store's order, or an unpaid one, is 404. */
    @Transactional
    MerchantOrderView merchantAction(UUID merchantOrderId, UUID merchantId, UUID actorUserId, Action action) {
        if (action == Action.CANCEL) {
            throw new IllegalArgumentException("Cancellation is an administrator action");
        }
        Locked mo = lock(merchantOrderId).filter(m -> m.merchantId().equals(merchantId))
                .orElseThrow(() -> new NotFoundException("Order not found"));
        apply(mo, action, actorUserId);
        return view(merchantOrderId);
    }

    /** PRD section 6: an administrator cancels an accepted order before it ships. Audited. */
    @Transactional
    MerchantOrderView adminCancel(UUID merchantOrderId, UUID adminUserId) {
        Locked mo = lock(merchantOrderId).orElseThrow(() -> new NotFoundException("Order not found"));
        if (apply(mo, Action.CANCEL, adminUserId)) {
            audit.recordAdminAction(adminUserId, "MERCHANT_ORDER_CANCELLED", "MERCHANT_ORDER", merchantOrderId);
        }
        return view(merchantOrderId);
    }

    /**
     * PRD AC16: no decision by the deadline fixed at payment time → rejected, with a full refund
     * obligation. Re-checked under the lock: if the merchant decided first, this does nothing.
     *
     * @return true if this call rejected the order
     */
    @Transactional
    boolean rejectIfDeadlinePassed(UUID merchantOrderId) {
        Optional<Locked> found = lock(merchantOrderId);
        if (found.isEmpty()) {
            return false;
        }
        Locked mo = found.get();
        Instant now = clock.instant();
        if (!mo.status().equals("PENDING_DECISION") || mo.decisionDeadline().isAfter(now)) {
            return false;
        }
        close(mo, "REJECTED", "DEADLINE", MerchantOrderTrigger.DEADLINE_REJECTION, null,
                "Returned: merchant did not respond by the deadline", now);
        String customerStatus = refreshCustomerOrderStatus(mo.customerOrderId(), now);
        publish(mo, OrderEvents.MERCHANT_ORDER_REJECTED, "REJECTED", "DEADLINE", customerStatus);
        return true;
    }

    @Transactional(readOnly = true)
    List<UUID> dueForDeadlineRejection(int limit) {
        return jdbc.sql("""
                SELECT id FROM order_merchant_order WHERE status = 'PENDING_DECISION' AND decision_deadline <= :now
                ORDER BY decision_deadline LIMIT :limit
                """)
            .param("now", Timestamp.from(clock.instant())).param("limit", limit)
            .query(UUID.class).list();
    }

    /** @return true if the state changed; false for a repeat of the operation that already won */
    private boolean apply(Locked mo, Action action, UUID actorUserId) {
        Instant now = clock.instant();
        String status = mo.status();
        switch (action) {
            case ACCEPT -> {
                if (List.of("ACCEPTED", "SHIPPED", "DELIVERED").contains(status)) {
                    return false;
                }
                requireDecidable(mo, now);
                update(mo.id(), "status = 'ACCEPTED', decided_at = :now", now);
            }
            case REJECT -> {
                if (status.equals("REJECTED")) {
                    return false;
                }
                requireDecidable(mo, now);
                close(mo, "REJECTED", "MERCHANT", MerchantOrderTrigger.MERCHANT_REJECTION, actorUserId,
                        "Returned: merchant rejected the order", now);
            }
            case SHIP -> {
                if (status.equals("SHIPPED") || status.equals("DELIVERED")) {
                    return false;
                }
                require(status.equals("ACCEPTED"), "Only an accepted order can be shipped; this one is " + status);
                update(mo.id(), "status = 'SHIPPED', shipped_at = :now", now);
            }
            case DELIVER -> {
                if (status.equals("DELIVERED")) {
                    return false;
                }
                require(status.equals("SHIPPED"), "Only a shipped order can be delivered; this one is " + status);
                update(mo.id(), "status = 'DELIVERED', delivered_at = :now", now);
            }
            case CANCEL -> {
                if (status.equals("CANCELLED")) {
                    return false;
                }
                require(!status.equals("SHIPPED") && !status.equals("DELIVERED"),
                        "This order has already shipped and can no longer be cancelled");
                require(status.equals("ACCEPTED"), "Only an accepted order can be cancelled; this one is " + status);
                close(mo, "CANCELLED", null, MerchantOrderTrigger.ADMIN_CANCELLATION, actorUserId,
                        "Returned: administrator cancelled the order", now);
            }
        }
        String customerStatus = refreshCustomerOrderStatus(mo.customerOrderId(), now);
        switch (action) {
            case ACCEPT -> publish(mo, OrderEvents.MERCHANT_ORDER_ACCEPTED, "ACCEPTED", null, customerStatus);
            case REJECT -> publish(mo, OrderEvents.MERCHANT_ORDER_REJECTED, "REJECTED", "MERCHANT", customerStatus);
            case SHIP -> publish(mo, OrderEvents.MERCHANT_ORDER_SHIPPED, "SHIPPED", null, customerStatus);
            case DELIVER -> publish(mo, OrderEvents.MERCHANT_ORDER_DELIVERED, "DELIVERED", null, customerStatus);
            case CANCEL -> publish(mo, OrderEvents.MERCHANT_ORDER_CANCELLED, "CANCELLED", null, customerStatus);
        }
        return true;
    }

    /** In the same transaction as the change: the event exists exactly when the change committed. */
    private void publish(Locked mo, String eventType, String status, String rejectionReason, String customerOrderStatus) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("customerOrderId", mo.customerOrderId());
        payload.put("merchantOrderId", mo.id());
        payload.put("merchantId", mo.merchantId());
        payload.put("status", status);
        payload.put("customerOrderStatus", customerOrderStatus);
        if (rejectionReason != null) {
            payload.put("rejectionReason", rejectionReason);
        }
        outbox.append(OrderEvents.TOPIC, OrderEvents.AGGREGATE, mo.customerOrderId(), eventType, payload);
    }

    private void requireDecidable(Locked mo, Instant now) {
        require(mo.status().equals("PENDING_DECISION"), "This order was already decided: " + mo.status());
        // At the deadline the order belongs to the automatic rejection, even if the job hasn't run yet.
        require(mo.decisionDeadline().isAfter(now), "The deadline to respond to this order has passed");
    }

    /**
     * Rejection, deadline rejection and cancellation: the stock goes back on the shelf once (auditable
     * RETURN movements) and the full subtotal becomes a refund obligation on the funding attempt.
     */
    private void close(Locked mo, String status, String rejectionReason, MerchantOrderTrigger trigger,
                       UUID actorUserId, String stockReason, Instant now) {
        jdbc.sql("""
                UPDATE order_merchant_order
                SET status = :status, rejection_reason = :reason,
                    decided_at = CASE WHEN :status = 'REJECTED' THEN :now ELSE decided_at END,
                    cancelled_at = CASE WHEN :status = 'CANCELLED' THEN :now ELSE cancelled_at END,
                    updated_at = :now
                WHERE id = :id
                """)
            .param("status", status).param("reason", rejectionReason, java.sql.Types.VARCHAR)
            .param("now", Timestamp.from(now)).param("id", mo.id())
            .update();
        stock.returnStock(mo.id(), quantities(mo.id()), actorUserId, stockReason + " " + mo.id());
        refunds.openForMerchantOrder(trigger, mo.id(), mo.customerOrderId(), mo.fundingAttemptId(), mo.subtotalPaise(),
                mo.fundingCapturePaise(), mo.sample());
    }

    private String refreshCustomerOrderStatus(UUID customerOrderId, Instant now) {
        List<String> statuses = jdbc.sql("SELECT status FROM order_merchant_order WHERE customer_order_id = :id")
                .param("id", customerOrderId).query(String.class).list();
        String status = CustomerOrderStatus.of(statuses);
        jdbc.sql("UPDATE order_customer_order SET status = :status, updated_at = :now WHERE id = :id")
            .param("status", status).param("now", Timestamp.from(now)).param("id", customerOrderId)
            .update();
        return status;
    }

    /**
     * Customer order first, then the merchant order: the lock order shared with payments. Locking the
     * customer order also stops two merchants' simultaneous changes from computing its status from
     * stale data. Unpaid merchant orders are invisible here.
     */
    private Optional<Locked> lock(UUID merchantOrderId) {
        Optional<UUID> customerOrderId = jdbc.sql("SELECT customer_order_id FROM order_merchant_order WHERE id = :id")
                .param("id", merchantOrderId).query(UUID.class).optional();
        if (customerOrderId.isEmpty()) {
            return Optional.empty();
        }
        // The funding attempt captured exactly the order total (PaymentStartService charges total_paise).
        record Funding(UUID attemptId, long capturedPaise, boolean sample) {
        }
        Optional<Funding> funding = jdbc.sql("SELECT funding_attempt_id, total_paise, sample FROM order_customer_order WHERE id = :id FOR UPDATE")
                .param("id", customerOrderId.get())
                .query((rs, i) -> {
                    UUID attemptId = rs.getObject("funding_attempt_id", UUID.class);
                    return Optional.ofNullable(attemptId == null ? null
                            : new Funding(attemptId, rs.getLong("total_paise"), rs.getBoolean("sample")));
                })
                .single();
        if (funding.isEmpty()) {
            return Optional.empty(); // not paid (yet): nothing for a merchant or admin to act on
        }
        return jdbc.sql("""
                SELECT id, customer_order_id, merchant_id, status, subtotal_paise, decision_deadline
                FROM order_merchant_order WHERE id = :id AND status NOT IN ('UNFUNDED', 'EXPIRED') FOR UPDATE
                """)
            .param("id", merchantOrderId)
            .query((rs, i) -> new Locked(rs.getObject("id", UUID.class), rs.getObject("customer_order_id", UUID.class),
                    rs.getObject("merchant_id", UUID.class), rs.getString("status"), rs.getLong("subtotal_paise"),
                    rs.getTimestamp("decision_deadline").toInstant(), funding.get().attemptId(),
                    funding.get().capturedPaise(), funding.get().sample()))
            .optional();
    }

    private Map<UUID, Integer> quantities(UUID merchantOrderId) {
        Map<UUID, Integer> quantities = new TreeMap<>();
        jdbc.sql("SELECT product_id, quantity FROM order_line WHERE merchant_order_id = :id")
            .param("id", merchantOrderId)
            .query((rs, i) -> quantities.put(rs.getObject("product_id", UUID.class), rs.getInt("quantity")))
            .list();
        return quantities;
    }

    private void update(UUID merchantOrderId, String assignments, Instant now) {
        jdbc.sql("UPDATE order_merchant_order SET " + assignments + ", updated_at = :now WHERE id = :id")
            .param("now", Timestamp.from(now)).param("id", merchantOrderId)
            .update();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new ConflictException(message);
        }
    }

    // ------------------------------------------------------------------ reads

    @Transactional(readOnly = true)
    List<MerchantOrderView> listForMerchant(UUID merchantId) {
        return list("m.merchant_id = :filter", merchantId);
    }

    /** Admin: accepted orders are the ones that can still be cancelled. Without the support demo's prepared orders. */
    @Transactional(readOnly = true)
    List<MerchantOrderView> listByStatus(String status) {
        return list("m.status = :filter AND NOT (SELECT c.sample FROM order_customer_order c WHERE c.id = m.customer_order_id)", status);
    }

    @Transactional(readOnly = true)
    MerchantOrderView viewForMerchant(UUID merchantOrderId, UUID merchantId) {
        MerchantOrderView view = view(merchantOrderId);
        if (!view.merchantId().equals(merchantId)) {
            throw new NotFoundException("Order not found");
        }
        return view;
    }

    private MerchantOrderView view(UUID merchantOrderId) {
        List<MerchantOrderView> found = list("m.id = :filter", merchantOrderId);
        if (found.isEmpty()) {
            throw new NotFoundException("Order not found");
        }
        return found.getFirst();
    }

    /** {@code where} is one of the fixed conditions above, never user input. */
    private List<MerchantOrderView> list(String where, Object filter) {
        record Row(UUID id, UUID customerOrderId, UUID merchantId, String status, String rejectionReason,
                   long subtotal, Instant createdAt, Instant deadline) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT m.id, m.customer_order_id, m.merchant_id, m.status, m.rejection_reason, m.subtotal_paise,
                       m.created_at, m.decision_deadline
                FROM order_merchant_order m
                WHERE m.status NOT IN ('UNFUNDED', 'EXPIRED') AND %s
                ORDER BY m.created_at DESC LIMIT 100
                """.formatted(where))
            .param("filter", filter)
            .query((rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getObject("customer_order_id", UUID.class),
                    rs.getObject("merchant_id", UUID.class), rs.getString("status"), rs.getString("rejection_reason"),
                    rs.getLong("subtotal_paise"), rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("decision_deadline").toInstant()))
            .list();
        Map<UUID, String> names = merchants.namesOf(rows.stream().map(Row::merchantId).distinct().toList());
        List<MerchantOrderView> views = new ArrayList<>();
        for (Row r : rows) {
            List<OrderService.LineView> lines = jdbc.sql("""
                    SELECT product_id, product_name, unit_price_paise, quantity, line_total_paise FROM order_line
                    WHERE merchant_order_id = :id ORDER BY product_name
                    """)
                .param("id", r.id())
                .query((rs, i) -> new OrderService.LineView(rs.getObject("product_id", UUID.class), rs.getString("product_name"),
                        rs.getLong("unit_price_paise"), rs.getInt("quantity"), rs.getLong("line_total_paise")))
                .list();
            views.add(new MerchantOrderView(r.id(), r.customerOrderId(), r.merchantId(), names.getOrDefault(r.merchantId(), ""),
                    r.status(), r.rejectionReason(), r.subtotal(), r.createdAt(), r.deadline(), lines));
        }
        return views;
    }
}
