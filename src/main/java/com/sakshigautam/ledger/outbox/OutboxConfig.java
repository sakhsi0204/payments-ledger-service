package com.sakshigautam.ledger.outbox;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

@Configuration(proxyBeanMethods = false)
class OutboxConfig {

    /** Kafka connects only when it is first used, so its beans do nothing when it isn't chosen. */
    @Bean
    EventSender eventSender(@Value("${ledger.event-publisher}") EventPublisherType type,
            KafkaTemplate<String, String> kafka, KafkaAdmin admin, ApplicationEventPublisher listeners) {
        return switch (type) {
            case KAFKA -> new KafkaEventSender(kafka, admin);
            case IN_PROCESS -> new InProcessEventSender(listeners);
        };
    }
}
