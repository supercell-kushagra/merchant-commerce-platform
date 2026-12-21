package com.merchantcommerce.platform.inventory.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * What other modules may do with stock. Every method that changes stock must run inside the
 * caller's transaction ({@code Propagation.MANDATORY}), so stock and the business state that caused
 * the change always commit together.
 *
 * <p>A reservation belongs to one customer order and, once payment starts, to one payment attempt
 * (ARCHITECTURE D11). At most one reservation per order is ACTIVE at a time. It ends exactly once:
 * CONSUMED (funding capture) or RELEASED (expiry, definitive failure, non-funding capture).
 */
public interface StockLedger {

    /**
     * Creates the empty stock row for a new product. Must run inside the transaction that creates
     * the product, so a product never exists without its stock row.
     */
    void openStock(UUID productId, UUID merchantId);

    /** Current counters for these products. Products without a stock row are left out. */
    Map<UUID, StockLevel> levels(Collection<UUID> productIds);

    /**
     * Checkout: reserves every quantity for one customer order, or nothing at all.
     *
     * @param quantities product ID → quantity (> 0)
     * @throws InsufficientStockException listing every product that is short; nothing is reserved
     */
    void reserve(UUID customerOrderId, Map<UUID, Integer> quantities);

    /**
     * Payment retry: a brand-new all-or-nothing reservation for the order, owned by the new attempt.
     * Released reservations are never reused (PRD rule 6).
     *
     * @throws InsufficientStockException listing every product that is short; nothing is reserved
     */
    void reserveForAttempt(UUID customerOrderId, UUID paymentAttemptId, Map<UUID, Integer> quantities);

    /**
     * First payment attempt: the checkout's reservation now backs this attempt.
     *
     * @return false if the order has no unassigned ACTIVE reservation
     */
    boolean assignToAttempt(UUID customerOrderId, UUID paymentAttemptId);

    /** Funding capture: on_hand and reserved both decrease (PRD AC4). Exactly once; false if not ACTIVE. */
    boolean consumeForAttempt(UUID paymentAttemptId);

    /** Definitive failure or non-funding capture: gives the attempt's stock back. Exactly once; false if not ACTIVE. */
    boolean releaseForAttempt(UUID paymentAttemptId);

    /** Expiry: gives back the order's ACTIVE reservation, whichever it is. Exactly once; false if none. */
    boolean release(UUID customerOrderId);

    /**
     * A rejected or cancelled merchant order: its sold units go back on the shelf (on_hand increases),
     * recorded as RETURN movements with who and why (PRD AC15, AC22). Exactly once per merchant order;
     * a repeat does nothing and returns false.
     *
     * @param quantities product ID → quantity sold in that merchant order
     */
    boolean returnStock(UUID merchantOrderId, Map<UUID, Integer> quantities, UUID actorUserId, String reason);
}
