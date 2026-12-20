package com.merchantcommerce.platform.order.api;

import java.time.Instant;
import java.util.UUID;

public record OrderSummary(UUID id, String status, long totalPaise, Instant createdAt, Instant expiresAt) {
}
