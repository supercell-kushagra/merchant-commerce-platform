package com.merchantcommerce.platform.merchant.api;

/**
 * PENDING: applied, waiting for an administrator. ACTIVE: products are visible and can be bought.
 * SUSPENDED: blocked by an administrator; products are hidden from customers.
 */
public enum MerchantStatus {
    PENDING, ACTIVE, SUSPENDED
}
