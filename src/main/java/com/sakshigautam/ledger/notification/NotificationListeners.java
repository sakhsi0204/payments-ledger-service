package com.sakshigautam.ledger.notification;

import com.sakshigautam.ledger.outbox.EventMessage;
import com.sakshigautam.ledger.outbox.EventTopics;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

/** Where events come in: from Kafka, or from inside the app when there is no Kafka. */
class NotificationListeners {

    private static final String CHOICE = "ledger.event-publisher";

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = CHOICE, havingValue = "kafka")
    static class FromKafka {

        private final NotificationService notifications;

        FromKafka(NotificationService notifications) {
            this.notifications = notifications;
        }

        /** Kafka is told that an event is done only after this returns, so a crash means a repeat, not a loss. */
        @KafkaListener(id = "ledger-notifications", topics = EventTopics.EVENTS)
        void on(String eventJson) {
            notifications.handle(eventJson);
        }

        /**
         * An event that can never work goes to the dead-letter topic at once. Any other problem, such as
         * a database that is down, is temporary: the event is tried until it works, at most 30 s apart.
         */
        @Bean
        DefaultErrorHandler retryOrDeadLetter(KafkaTemplate<String, String> kafka) {
            ExponentialBackOff forever = new ExponentialBackOff(500, 2);
            forever.setMaxInterval(30_000);
            DefaultErrorHandler handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafka,
                    (event, exception) -> new TopicPartition(EventTopics.DEAD_LETTERS, -1)), forever);
            handler.addNotRetryableExceptions(JacksonException.class, DataIntegrityViolationException.class);
            return handler;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = CHOICE, havingValue = "in-process")
    static class FromInsideTheApp {

        private final NotificationService notifications;

        FromInsideTheApp(NotificationService notifications) {
            this.notifications = notifications;
        }

        /** If this throws, the outbox tries the event again later. */
        @EventListener
        void on(EventMessage event) {
            notifications.handle(event.json());
        }
    }
}
