package com.merchantcommerce.platform.outbox;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.merchantcommerce.platform.outbox.api.Outbox;
import com.merchantcommerce.platform.outbox.api.ProcessedEvents;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

@Service
class OutboxService implements Outbox, ProcessedEvents {

    static final int SCHEMA_VERSION = 1;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;

    OutboxService(JdbcClient jdbc, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String topic, String aggregateType, UUID aggregateId, String eventType, Map<String, ?> payload) {
        Instant now = clock.instant();
        jdbc.sql("""
                INSERT INTO outbox_event (id, topic, aggregate_type, aggregate_id, event_type, schema_version, payload,
                                          occurred_at, next_attempt_at)
                VALUES (:id, :topic, :aggregateType, :aggregateId, :eventType, :version, CAST(:payload AS jsonb), :now, :now)
                """)
            .param("id", UUID.randomUUID()).param("topic", topic).param("aggregateType", aggregateType)
            .param("aggregateId", aggregateId).param("eventType", eventType).param("version", SCHEMA_VERSION)
            .param("payload", json.writeValueAsString(payload)).param("now", Timestamp.from(now))
            .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstTime(String consumer, UUID eventId) {
        return jdbc.sql("""
                INSERT INTO outbox_processed_event (consumer, event_id, processed_at) VALUES (:consumer, :event, :now)
                ON CONFLICT (consumer, event_id) DO NOTHING
                """)
            .param("consumer", consumer).param("event", eventId).param("now", Timestamp.from(clock.instant()))
            .update() == 1;
    }
}
