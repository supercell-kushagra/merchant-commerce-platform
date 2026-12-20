package com.merchantcommerce.platform.inventory.api;

/** Stock counters for one product. Only {@link #available()} can be sold. */
public record StockLevel(int onHand, int reserved) {

    public static final StockLevel NONE = new StockLevel(0, 0);

    public int available() {
        return onHand - reserved;
    }
}
