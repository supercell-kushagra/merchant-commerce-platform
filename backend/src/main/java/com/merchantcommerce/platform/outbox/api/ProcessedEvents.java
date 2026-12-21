package com.merchantcommerce.platform.outbox.api;

import java.util.UUID;

/**
 * Makes a Kafka consumer idempotent (ARCHITECTURE §6). Kafka delivers at least once, so a consumer
 * calls this first, in the same transaction as its own changes: a redelivered event returns false and
 * the consumer skips it. If the consumer's transaction rolls back, so does the record, and the
 * redelivery is processed normally.
 */
public interface ProcessedEvents {

    /** Must run inside the caller's transaction. @return true the first time this consumer sees the event */
    boolean firstTime(String consumer, UUID eventId);
}
