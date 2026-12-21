package com.merchantcommerce.platform.ops;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import com.merchantcommerce.platform.order.api.OrderEvents;
import com.merchantcommerce.platform.outbox.api.EventEnvelope;
import com.merchantcommerce.platform.outbox.api.ProcessedEvents;
import com.merchantcommerce.platform.refund.api.RefundEvents;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the per-order activity timeline administrators use to investigate an order (PRD section 6),
 * from order and refund events. A read model only: it never changes another module's state, and it
 * could be rebuilt by replaying the topics with a fresh consumer group.
 */
@Component
class OrderActivityProjection {

    static final String CONSUMER = "ops-order-activity";

    private final JdbcClient jdbc;
    private final ProcessedEvents processed;
    private final JsonMapper json;
    private final Clock clock;

    OrderActivityProjection(JdbcClient jdbc, ProcessedEvents processed, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.processed = processed;
        this.json = json;
        this.clock = clock;
    }

    @KafkaListener(topics = {OrderEvents.TOPIC, RefundEvents.TOPIC}, groupId = CONSUMER)
    @Transactional
    void on(String message) {
        EventEnvelope event = EventEnvelope.parse(json, message);
        if (!processed.firstTime(CONSUMER, event.eventId())) {
            return; // redelivered: already in the timeline
        }
        UUID customerOrderId = event.uuid("customerOrderId");
        if (customerOrderId == null) {
            throw new IllegalArgumentException(event.eventType() + " event has no customerOrderId");
        }
        jdbc.sql("""
                INSERT INTO ops_order_activity (event_id, customer_order_id, event_type, occurred_at, details, recorded_at)
                VALUES (:event, :order, :type, :occurred, CAST(:details AS jsonb), :now)
                """)
            .param("event", event.eventId()).param("order", customerOrderId).param("type", event.eventType())
            .param("occurred", Timestamp.from(event.occurredAt())).param("details", json.writeValueAsString(event.payload()))
            .param("now", Timestamp.from(clock.instant()))
            .update();
    }
}
