package com.sakshigautam.ledger.outbox;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

/** Sends events to Kafka. Events with the same key go to the same partition, which keeps their order. */
class KafkaEventSender implements EventSender {

    static final String TOPIC = "ledger.events";
    static final String DEAD_LETTER_TOPIC = "ledger.events.dlt";
    static final String REASON_HEADER = "reason";
    private static final int PARTITIONS = 6;

    private static final Logger log = LoggerFactory.getLogger(KafkaEventSender.class);

    private final KafkaTemplate<String, String> kafka;
    private final KafkaAdmin admin;
    private boolean topicsExist;

    KafkaEventSender(KafkaTemplate<String, String> kafka, KafkaAdmin admin) {
        this.kafka = kafka;
        this.admin = admin;
    }

    /** Creates the topics on first use rather than at startup, so the app also starts without Kafka. */
    @Override
    public synchronized boolean isReady() {
        if (!topicsExist) {
            try {
                admin.createOrModifyTopics(
                        TopicBuilder.name(TOPIC).partitions(PARTITIONS).replicas(1).build(),
                        TopicBuilder.name(DEAD_LETTER_TOPIC).partitions(1).replicas(1).build());
                topicsExist = true;
            } catch (KafkaException exception) {
                log.warn("Kafka can't be reached, so events wait in the outbox: {}", exception.getMessage());
            }
        }
        return topicsExist;
    }

    @Override
    public void send(EventMessage event) throws Exception {
        deliver(new ProducerRecord<>(TOPIC, event.key(), event.json()));
    }

    @Override
    public void sendToDeadLetters(EventMessage event, Exception reason) throws Exception {
        ProducerRecord<String, String> message = new ProducerRecord<>(DEAD_LETTER_TOPIC, event.key(), event.json());
        message.headers().add(REASON_HEADER, String.valueOf(reason).getBytes(StandardCharsets.UTF_8));
        deliver(message);
    }

    /** Waits for Kafka's answer. The time limits are set in application.yml. */
    private void deliver(ProducerRecord<String, String> message) throws Exception {
        try {
            kafka.send(message).get();
        } catch (ExecutionException exception) {
            throw exception.getCause() instanceof Exception cause ? cause : exception;
        }
    }
}
