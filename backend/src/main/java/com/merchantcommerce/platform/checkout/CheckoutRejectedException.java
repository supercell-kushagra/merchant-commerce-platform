package com.merchantcommerce.platform.checkout;

import java.util.List;

/**
 * Checkout refused for a business reason the customer can act on. Thrown inside the checkout
 * transaction, so everything (including the idempotency key claim) rolls back.
 */
class CheckoutRejectedException extends RuntimeException {

    enum Reason { PRODUCT_UNAVAILABLE, PRICE_CHANGED, OUT_OF_STOCK, ORDER_EXPIRED, ALREADY_PAID, PAYMENT_IN_PROGRESS }

    /** For PRICE_CHANGED: what the customer saw and what the price is now. Null for other reasons. */
    record PriceChange(String productId, long displayedPricePaise, long currentPricePaise) {
    }

    private final Reason reason;
    private final List<String> productIds;
    private final List<PriceChange> priceChanges;

    CheckoutRejectedException(Reason reason, String message, List<String> productIds, List<PriceChange> priceChanges) {
        super(message);
        this.reason = reason;
        this.productIds = productIds;
        this.priceChanges = priceChanges;
    }

    Reason reason() {
        return reason;
    }

    List<String> productIds() {
        return productIds;
    }

    List<PriceChange> priceChanges() {
        return priceChanges;
    }
}
