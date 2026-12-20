package com.merchantcommerce.platform.inventory.api;

import java.util.List;
import java.util.UUID;

/** Reservation refused: these products don't have enough available stock. Nothing was reserved. */
public class InsufficientStockException extends RuntimeException {

    private final List<UUID> productIds;

    public InsufficientStockException(List<UUID> productIds) {
        super("Not enough stock for " + productIds.size() + " product(s)");
        this.productIds = List.copyOf(productIds);
    }

    public List<UUID> productIds() {
        return productIds;
    }
}
