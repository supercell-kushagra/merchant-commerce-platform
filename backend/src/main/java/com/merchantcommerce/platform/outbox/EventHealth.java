package com.merchantcommerce.platform.outbox;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.outbox.api.EventPipeline;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * How the event pipeline is doing, for the admin API and as metrics on /actuator/prometheus:
 * {@code outbox_backlog} (events not yet published), {@code outbox_oldest_unpublished_seconds}
 * (how stale the oldest is) and {@code events_dead_letters} (messages consumers gave up on).
 */
@Component
class EventHealth implements EventPipeline {

    record Summary(long backlog, Instant oldestUnpublishedAt, long deadLetters, List<FailingEvent> failing,
                   List<DeadLetter> recentDeadLetters) {
    }

    record FailingEvent(UUID id, String topic, String eventType, UUID aggregateId, Instant occurredAt, int attempts,
                        String lastError, Instant nextAttemptAt) {
    }

    record DeadLetter(UUID id, String topic, String key, String payload, String error, Instant receivedAt) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    EventHealth(JdbcClient jdbc, Clock clock, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.clock = clock;
        Gauge.builder("outbox.backlog", this, EventHealth::backlog)
            .description("Outbox events not yet published to Kafka").register(registry);
        Gauge.builder("outbox.oldest.unpublished", this, EventHealth::oldestUnpublishedSeconds).baseUnit("seconds")
            .description("Age of the oldest unpublished outbox event").register(registry);
        Gauge.builder("events.dead.letters", this, EventHealth::deadLetters)
            .description("Messages consumers could not process").register(registry);
    }

    @Transactional(readOnly = true)
    Summary summary() {
        List<FailingEvent> failing = jdbc.sql("""
                SELECT id, topic, event_type, aggregate_id, occurred_at, publish_attempts, last_error, next_attempt_at
                FROM outbox_event WHERE published_at IS NULL AND publish_attempts > 0 ORDER BY position LIMIT 50
                """)
            .query((rs, i) -> new FailingEvent(rs.getObject("id", UUID.class), rs.getString("topic"), rs.getString("event_type"),
                    rs.getObject("aggregate_id", UUID.class), rs.getTimestamp("occurred_at").toInstant(),
                    rs.getInt("publish_attempts"), rs.getString("last_error"), rs.getTimestamp("next_attempt_at").toInstant()))
            .list();
        List<DeadLetter> deadLetters = jdbc.sql("""
                SELECT id, topic, record_key, payload, error, received_at FROM outbox_dead_letter ORDER BY received_at DESC LIMIT 50
                """)
            .query((rs, i) -> new DeadLetter(rs.getObject("id", UUID.class), rs.getString("topic"), rs.getString("record_key"),
                    rs.getString("payload"), rs.getString("error"), rs.getTimestamp("received_at").toInstant()))
            .list();
        return new Summary(backlog(), oldestUnpublished(), deadLetters(), failing, deadLetters);
    }

    @Override
    @Transactional(readOnly = true)
    public PipelineHealth health() {
        long failing = jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NULL AND publish_attempts > 0")
                .query(Long.class).single();
        return new PipelineHealth(backlog(), failing, deadLetters());
    }

    long backlog() {
        return jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NULL").query(Long.class).single();
    }

    long deadLetters() {
        return jdbc.sql("SELECT count(*) FROM outbox_dead_letter").query(Long.class).single();
    }

    private Instant oldestUnpublished() {
        // min() of no rows is one row holding NULL, which single() refuses; wrap it.
        return jdbc.sql("SELECT min(occurred_at) FROM outbox_event WHERE published_at IS NULL")
                .query((rs, i) -> java.util.Optional.ofNullable(rs.getTimestamp(1)).map(Timestamp::toInstant))
                .single().orElse(null);
    }

    private double oldestUnpublishedSeconds() {
        Instant oldest = oldestUnpublished();
        return oldest == null ? 0 : Math.max(0, clock.instant().getEpochSecond() - oldest.getEpochSecond());
    }
}
