package com.merchantcommerce.platform.inventory.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** What other modules may do with stock. Reservation operations arrive with checkout. */
public interface StockLedger {

    /**
     * Creates the empty stock row for a new product. Must run inside the transaction that creates
     * the product, so a product never exists without its stock row.
     */
    void openStock(UUID productId, UUID merchantId);

    /** Current counters for these products. Products without a stock row are left out. */
    Map<UUID, StockLevel> levels(Collection<UUID> productIds);

    /**
     * Reserves every quantity for one customer order, or nothing at all. Must run inside the caller's
     * transaction (checkout), so the reservation and the order commit together.
     *
     * @param quantities product ID → quantity (> 0)
     * @throws InsufficientStockException listing every product that is short; nothing is reserved
     */
    void reserve(UUID customerOrderId, Map<UUID, Integer> quantities);

    /**
     * Gives the order's reserved stock back. Exactly once: if the reservation was already released
     * (or consumed), this does nothing and returns false. Must run inside the caller's transaction.
     */
    boolean release(UUID customerOrderId);
}
