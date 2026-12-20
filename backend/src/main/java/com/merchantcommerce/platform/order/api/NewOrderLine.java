package com.merchantcommerce.platform.order.api;

import java.util.UUID;

/** One product line with the price snapshot taken at checkout. */
public record NewOrderLine(UUID productId, UUID merchantId, String productName, long unitPricePaise, int quantity) {

    public long lineTotalPaise() {
        return unitPricePaise * quantity;
    }
}
