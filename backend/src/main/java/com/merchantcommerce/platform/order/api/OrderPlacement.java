package com.merchantcommerce.platform.order.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OrderPlacement {

    /**
     * Creates the customer order (PENDING_PAYMENT) and one UNFUNDED merchant order per merchant, with
     * the given price snapshots. Must run inside the checkout transaction.
     */
    OrderSummary placePendingPayment(UUID orderId, UUID customerUserId, List<NewOrderLine> lines,
                                     Instant createdAt, Instant expiresAt);

    /** Summary of an order that belongs to this customer. */
    OrderSummary summaryOf(UUID orderId, UUID customerUserId);
}
