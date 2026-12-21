package com.merchantcommerce.platform.outbox;

import java.time.Duration;

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * What happens when a consumer throws (ARCHITECTURE §7): a few quick retries with exponential
 * backoff, then the record goes to {@code <topic>.DLT} and the consumer moves on, so one bad message
 * can't stall a partition. A message that isn't a valid event envelope skips the retries.
 * Spring Boot plugs this handler into every {@code @KafkaListener}.
 */
@Configuration(proxyBeanMethods = false)
class EventConsumerConfig {

    static final String DEAD_LETTER_SUFFIX = ".DLT";

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<?, ?> kafka,
                                          @Value("${app.events.consumer-retry-initial:PT0.5S}") Duration initial,
                                          @Value("${app.events.consumer-retries:3}") int retries) {
        ExponentialBackOff backOff = new ExponentialBackOff(initial.toMillis(), 2.0);
        backOff.setMaxAttempts(retries);
        // Explicit destination: <topic>.DLT, same partition. (Spring Kafka 4 changed its default suffix
        // to "-dlt"; naming it here keeps the topics we create and the recorder's pattern in step.)
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, exception) -> new TopicPartition(record.topic() + DEAD_LETTER_SUFFIX, record.partition()));
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(IllegalArgumentException.class, tools.jackson.core.JacksonException.class);
        return handler;
    }
}
