package com.merchantcommerce.platform.order.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the helpdesk module may see and do with orders. Every method takes the customer, and an order of
 * another customer is "not found": the helpdesk can never mix customers up, whatever its caller sends.
 */
public interface OrderSupport {

    record Line(String productName, int quantity, long lineTotalPaise) {
    }

    record StorePart(UUID id, UUID merchantId, String merchantName, String status, String rejectionReason,
                     long subtotalPaise, Instant decisionDeadline, Instant decidedAt, Instant shippedAt,
                     Instant deliveredAt, Instant cancelledAt, List<Line> lines) {
    }

    record OrderDetail(OrderSummary summary, List<StorePart> parts) {
    }

    /** The customer's latest orders, newest first. */
    List<OrderSummary> ordersOf(UUID customerUserId);

    OrderDetail orderOf(UUID customerOrderId, UUID customerUserId);

    /**
     * Cancels an accepted store part: the same rules, locks and refund as an administrator's
     * cancellation. 409 if it has shipped or was never accepted. Repeating it changes nothing.
     */
    void cancel(UUID merchantOrderId, UUID customerUserId, UUID actorUserId);

    enum StoreAction { ACCEPT, REJECT, SHIP, DELIVER }

    /** Plays the store's part for prepared sample orders. The caller makes sure it is a sample store. */
    void actForStore(UUID merchantOrderId, UUID merchantId, UUID actorUserId, StoreAction action);
}
