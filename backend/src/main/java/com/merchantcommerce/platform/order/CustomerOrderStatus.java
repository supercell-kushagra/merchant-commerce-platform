package com.merchantcommerce.platform.order;

import java.util.Collection;

/**
 * The customer order's status once it is paid, derived from its merchant orders (PRD section 8, AC20).
 * A merchant order is "in progress" until it is delivered, rejected or cancelled.
 *
 * <p>PRD open question 7 (decided 2026-12-21): something delivered, something rejected or cancelled and
 * something still in progress is PARTIALLY_FULFILLED; the refund for the closed part is tracked separately.
 */
final class CustomerOrderStatus {

    private CustomerOrderStatus() {
    }

    static String of(Collection<String> merchantOrderStatuses) {
        long delivered = merchantOrderStatuses.stream().filter("DELIVERED"::equals).count();
        long closed = merchantOrderStatuses.stream().filter(s -> s.equals("REJECTED") || s.equals("CANCELLED")).count();
        long inProgress = merchantOrderStatuses.size() - delivered - closed;
        if (merchantOrderStatuses.isEmpty()) {
            throw new IllegalArgumentException("A customer order has at least one merchant order");
        }
        if (delivered == merchantOrderStatuses.size()) {
            return "COMPLETED";
        }
        if (closed == merchantOrderStatuses.size()) {
            return "CANCELLED";
        }
        if (delivered > 0) {
            return inProgress > 0 ? "PARTIALLY_FULFILLED" : "PARTIALLY_COMPLETED";
        }
        return "PROCESSING";
    }
}
