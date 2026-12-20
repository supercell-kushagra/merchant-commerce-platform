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
}
