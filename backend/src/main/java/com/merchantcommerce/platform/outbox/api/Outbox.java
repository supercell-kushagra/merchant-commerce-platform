package com.merchantcommerce.platform.outbox.api;

import java.util.Map;
import java.util.UUID;

/**
 * Records a domain event in the caller's transaction (ARCHITECTURE §6, transactional outbox). If the
 * transaction rolls back, the event never existed; if it commits, the relay will publish it to Kafka.
 * There is no window where the change happened but the event is lost, or the reverse.
 */
public interface Outbox {

    /**
     * Must run inside the caller's transaction.
     *
     * @param topic       the owning aggregate's topic, e.g. {@code order.customer-order.v1}
     * @param aggregateId the Kafka key: events of one aggregate stay in order
     * @param payload     JSON-serialisable; consumers ignore fields they don't know (additive changes only)
     */
    void append(String topic, String aggregateType, UUID aggregateId, String eventType, Map<String, ?> payload);
}
