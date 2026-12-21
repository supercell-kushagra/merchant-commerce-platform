package com.merchantcommerce.platform.outbox;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import com.merchantcommerce.platform.common.retry.Backoff;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes committed outbox rows to Kafka (ARCHITECTURE §6).
 *
 * <ul>
 *   <li><b>One relay at a time:</b> a transaction-scoped PostgreSQL advisory lock. A second app
 *       instance skips its turn instead of publishing the same rows, or later rows of an aggregate
 *       before earlier ones.</li>
 *   <li><b>Order per aggregate:</b> rows go out in insertion order, keyed by aggregate ID, so Kafka
 *       keeps one aggregate's events in order. If a row fails, later rows of the same aggregate wait;
 *       other aggregates carry on.</li>
 *   <li><b>At least once:</b> a row is marked published only after Kafka acknowledged it (acks=all,
 *       idempotent producer). A crash after the send but before the commit publishes it again later;
 *       consumers are idempotent.</li>
 *   <li><b>Failures retry indefinitely</b> with backoff; the backlog is a metric and shown to admins.</li>
 * </ul>
 */
@Component
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    /** Any constant shared by all instances; it identifies "the relay" to pg_try_advisory_xact_lock. */
    private static final long RELAY_LOCK = 7_310_001L;

    private record Row(UUID id, String topic, String aggregateType, UUID aggregateId, String eventType, int schemaVersion,
                       String payload, Instant occurredAt, Instant nextAttemptAt, int attempts) {
    }

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;
    private final Duration retention;

    OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, JsonMapper json, Clock clock,
                @Value("${app.events.relay-batch-size:100}") int batchSize,
                @Value("${app.events.send-timeout:PT10S}") Duration sendTimeout,
                @Value("${app.events.published-retention:P7D}") Duration retention) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.json = json;
        this.clock = clock;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.retention = retention;
    }

    @Scheduled(fixedDelayString = "${app.events.relay-interval:PT1S}", initialDelayString = "${app.events.relay-initial-delay:PT10S}")
    void run() {
        try {
            publishDue();
        } catch (RuntimeException e) {
            log.error("Outbox relay run failed; next run will retry", e);
        }
    }

    /** @return how many events this call published */
    @Transactional
    int publishDue() {
        boolean mine = jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)").param("key", RELAY_LOCK).query(Boolean.class).single();
        if (!mine) {
            return 0;
        }
        List<Row> rows = jdbc.sql("""
                SELECT id, topic, aggregate_type, aggregate_id, event_type, schema_version, payload::text AS payload,
                       occurred_at, next_attempt_at, publish_attempts
                FROM outbox_event WHERE published_at IS NULL ORDER BY position LIMIT :limit
                """)
            .param("limit", batchSize)
            .query((rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getString("topic"), rs.getString("aggregate_type"),
                    rs.getObject("aggregate_id", UUID.class), rs.getString("event_type"), rs.getInt("schema_version"),
                    rs.getString("payload"), rs.getTimestamp("occurred_at").toInstant(),
                    rs.getTimestamp("next_attempt_at").toInstant(), rs.getInt("publish_attempts")))
            .list();
        Instant now = clock.instant();
        Set<UUID> waiting = new HashSet<>();
        int published = 0;
        for (Row row : rows) {
            if (waiting.contains(row.aggregateId())) {
                continue; // an earlier event of this aggregate hasn't gone out yet
            }
            if (row.nextAttemptAt().isAfter(now)) {
                waiting.add(row.aggregateId());
                continue;
            }
            try {
                kafka.send(row.topic(), row.aggregateId().toString(), envelope(row)).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed(row, e, now);
                break;
            } catch (Exception e) {
                failed(row, e, now);
                waiting.add(row.aggregateId());
                continue;
            }
            jdbc.sql("UPDATE outbox_event SET published_at = :now WHERE id = :id")
                .param("now", Timestamp.from(now)).param("id", row.id()).update();
            published++;
        }
        return published;
    }

    /** Published rows are only history; keep a week of them for investigation. */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "${app.events.cleanup-initial-delay:PT5M}")
    @Transactional
    void deleteOldPublished() {
        int deleted = jdbc.sql("DELETE FROM outbox_event WHERE published_at < :cutoff")
                .param("cutoff", Timestamp.from(clock.instant().minus(retention))).update();
        if (deleted > 0) {
            log.info("Deleted {} published outbox events older than {}", deleted, retention);
        }
    }

    private String envelope(Row row) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", row.id().toString());
        envelope.put("eventType", row.eventType());
        envelope.put("schemaVersion", row.schemaVersion());
        envelope.put("aggregateType", row.aggregateType());
        envelope.put("aggregateId", row.aggregateId().toString());
        envelope.put("occurredAt", row.occurredAt().toString());
        envelope.put("payload", json.readTree(row.payload()));
        return json.writeValueAsString(envelope);
    }

    private void failed(Row row, Exception e, Instant now) {
        Throwable cause = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
        String message = (cause.getClass().getSimpleName() + ": " + cause.getMessage());
        Instant next = now.plus(Backoff.next(row.attempts(), Duration.ofSeconds(1), Duration.ofMinutes(1), ThreadLocalRandom.current()));
        jdbc.sql("""
                UPDATE outbox_event SET publish_attempts = publish_attempts + 1, last_error = :error, next_attempt_at = :next
                WHERE id = :id
                """)
            .param("error", message.length() > 500 ? message.substring(0, 500) : message)
            .param("next", Timestamp.from(next)).param("id", row.id())
            .update();
        log.warn("Could not publish outbox event {} ({} to {}); will retry: {}", row.id(), row.eventType(), row.topic(), message);
    }
}
