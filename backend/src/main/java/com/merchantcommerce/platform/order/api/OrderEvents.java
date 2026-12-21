package com.merchantcommerce.platform.order.api;

/**
 * Facts the order module publishes after they commit (ARCHITECTURE §6). One topic for the customer
 * order aggregate, keyed by customer order ID, so all of one order's events stay in order. Every
 * payload carries {@code customerOrderId}.
 */
public final class OrderEvents {

    public static final String TOPIC = "order.customer-order.v1";
    public static final String AGGREGATE = "CustomerOrder";

    public static final String ORDER_PAID = "ORDER_PAID";
    public static final String ORDER_EXPIRED = "ORDER_EXPIRED";
    public static final String MERCHANT_ORDER_ACCEPTED = "MERCHANT_ORDER_ACCEPTED";
    public static final String MERCHANT_ORDER_REJECTED = "MERCHANT_ORDER_REJECTED";
    public static final String MERCHANT_ORDER_SHIPPED = "MERCHANT_ORDER_SHIPPED";
    public static final String MERCHANT_ORDER_DELIVERED = "MERCHANT_ORDER_DELIVERED";
    public static final String MERCHANT_ORDER_CANCELLED = "MERCHANT_ORDER_CANCELLED";

    private OrderEvents() {
    }
}
