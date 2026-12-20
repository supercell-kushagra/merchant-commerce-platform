package com.merchantcommerce.platform;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real PostgreSQL and Kafka for integration tests. Image versions are pinned to match
 * infrastructure/compose.local.yaml so tests run against the same versions as local development.
 *
 * <p>The containers are static: one PostgreSQL and one Kafka per test JVM, shared by every Spring
 * test context (MockMvc tests and real-server tests need different contexts). Starting a fresh pair
 * per context was slower and, in CI, a second Kafka container hung during start-up.
 * {@code destroyMethod = ""} stops the first context that closes from stopping containers another
 * context still uses; Testcontainers removes them when the JVM exits.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka-native:4.1.1"));

    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Bean(destroyMethod = "")
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return KAFKA;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return POSTGRES;
    }
}
