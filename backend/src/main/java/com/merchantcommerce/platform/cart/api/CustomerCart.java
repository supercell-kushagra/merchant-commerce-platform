package com.merchantcommerce.platform.cart.api;

import java.util.Collection;
import java.util.UUID;

public interface CustomerCart {

    /** Removes purchased products from the cart, inside the checkout's transaction. */
    void removeProducts(UUID customerUserId, Collection<UUID> productIds);
}
