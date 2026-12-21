package com.merchantcommerce.platform.outbox;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.stereotype.Component;

/**
 * Copies every dead-lettered message into {@code outbox_dead_letter} so administrators can see it and
 * the count is a metric. Keyed by the DLT record's position, so a redelivery adds nothing.
 */
@Component
class DeadLetterRecorder {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterRecorder.class);

    private final JdbcClient jdbc;
    private final Clock clock;

    DeadLetterRecorder(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @KafkaListener(topicPattern = ".*\\.DLT", groupId = "dead-letter-recorder")
    void record(ConsumerRecord<String, String> record) {
        Header error = record.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        String message = error == null ? null : new String(error.value(), StandardCharsets.UTF_8);
        int inserted = jdbc.sql("""
                INSERT INTO outbox_dead_letter (id, topic, partition_no, record_offset, record_key, payload, error, received_at)
                VALUES (:id, :topic, :partition, :offset, :key, :payload, :error, :now)
                ON CONFLICT (topic, partition_no, record_offset) DO NOTHING
                """)
            .param("id", UUID.randomUUID()).param("topic", record.topic()).param("partition", record.partition())
            .param("offset", record.offset()).param("key", record.key(), java.sql.Types.VARCHAR)
            .param("payload", record.value(), java.sql.Types.VARCHAR).param("error", message, java.sql.Types.VARCHAR)
            .param("now", Timestamp.from(clock.instant()))
            .update();
        if (inserted == 1) {
            log.error("Dead letter on {} (key {}): {}", record.topic(), record.key(), message);
        }
    }
}
