package com.merchantcommerce.platform.refund;

import com.merchantcommerce.platform.outbox.api.EventEnvelope;
import com.merchantcommerce.platform.refund.api.RefundEvents;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

/**
 * Starts paying an obligation back as soon as it is opened, instead of waiting up to 15 s for
 * {@link RefundJob}'s sweep, which stays as the safety net (ARCHITECTURE §6). Idempotent: the event is
 * recorded as processed in the same transaction that starts the attempt.
 */
@Component
class RefundEventListener {

    static final String CONSUMER = "refund-executor";

    private final RefundAttemptService attempts;
    private final RefundExecutor executor;
    private final JsonMapper json;

    RefundEventListener(RefundAttemptService attempts, RefundExecutor executor, JsonMapper json) {
        this.attempts = attempts;
        this.executor = executor;
        this.json = json;
    }

    @KafkaListener(topics = RefundEvents.TOPIC, groupId = CONSUMER)
    void on(String message) {
        EventEnvelope event = EventEnvelope.parse(json, message);
        if (!event.eventType().equals(RefundEvents.OBLIGATION_OPENED)) {
            return;
        }
        // The provider call happens after the transaction commits, as in every other refund path.
        attempts.startForEvent(CONSUMER, event.eventId(), event.uuid("obligationId")).ifPresent(executor::send);
    }
}
