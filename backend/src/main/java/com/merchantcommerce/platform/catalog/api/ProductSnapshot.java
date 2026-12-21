package com.merchantcommerce.platform.catalog.api;

import java.util.UUID;

/**
 * A product as it is RIGHT NOW: the authoritative price for checkout. {@code purchasable} is true only
 * if the product is listed and its merchant is ACTIVE (a suspended merchant blocks new checkouts).
 */
public record ProductSnapshot(UUID id, UUID merchantId, String merchantName, String name,
                              long pricePaise, boolean purchasable, String imageKey) {
}
