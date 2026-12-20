package com.merchantcommerce.platform.order.api;

import java.time.Instant;
import java.util.UUID;

/**
 * @param paymentStatus the current payment attempt's status as the order last heard it (null before
 *                      the first attempt): IN_PROGRESS, UNKNOWN, FAILED or CAPTURED
 * @param expiresAt     when the unpaid order expires; null while an attempt is running or once paid
 */
public record OrderSummary(UUID id, String status, String paymentStatus, long totalPaise, Instant createdAt,
                           Instant expiresAt) {
}
