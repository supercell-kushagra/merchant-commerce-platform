package com.merchantcommerce.platform.order;

import com.merchantcommerce.platform.order.api.OrderEvents;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * The order topic and its dead-letter topic, created at start-up if missing. Three partitions so
 * consumers could scale out later; the dead-letter topic needs as many, because a failed record is
 * sent to the same partition number there.
 */
@Configuration(proxyBeanMethods = false)
class OrderEventsConfig {

    @Bean
    NewTopic orderEventsTopic() {
        return TopicBuilder.name(OrderEvents.TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic orderEventsDeadLetterTopic() {
        return TopicBuilder.name(OrderEvents.TOPIC + ".DLT").partitions(3).replicas(1).build();
    }
}
