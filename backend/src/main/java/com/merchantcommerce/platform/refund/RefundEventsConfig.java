package com.merchantcommerce.platform.refund;

import com.merchantcommerce.platform.refund.api.RefundEvents;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** The refund topic and its dead-letter topic (same partition count, see OrderEventsConfig). */
@Configuration(proxyBeanMethods = false)
class RefundEventsConfig {

    @Bean
    NewTopic refundEventsTopic() {
        return TopicBuilder.name(RefundEvents.TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic refundEventsDeadLetterTopic() {
        return TopicBuilder.name(RefundEvents.TOPIC + ".DLT").partitions(3).replicas(1).build();
    }
}
