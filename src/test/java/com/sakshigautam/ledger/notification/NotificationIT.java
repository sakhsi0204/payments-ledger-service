package com.sakshigautam.ledger.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.outbox.EventTopics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** Puts messages into the real Kafka and looks at what the consumer makes of them. */
@IntegrationTest
class NotificationIT {

    /** Far above the IDs of real events, which other tests create. */
    private static final AtomicLong NEXT_ID = new AtomicLong(1_000_000_000);

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    KafkaContainer broker;

    @Autowired
    NotificationService notifications;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    JdbcTemplate jdbc;

    UUID from;
    UUID to;

    @BeforeEach
    void setUp() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker.getBootstrapServers()))) {
            createIfMissing(admin, new NewTopic(EventTopics.EVENTS, 6, (short) 1));
            createIfMissing(admin, new NewTopic(EventTopics.DEAD_LETTERS, 1, (short) 1));
        }
        from = ledger.accountWith(0);
        to = ledger.accountWith(0);
    }

    @Test
    void anEventThatArrivesThreeTimesGivesOneNotification() {
        long event = NEXT_ID.incrementAndGet();
        for (int i = 0; i < 3; i++) {
            send(event(event, to));
        }
        long last = NEXT_ID.incrementAndGet();
        send(event(last, to));

        awaitNotification(last);   // same key, so the three before it have been read
        assertThat(jdbc.queryForList("select message from notifications where event_id = ?", String.class, event))
                .containsExactly("You received ₹3.00");
        assertThat(jdbc.queryForObject("select account_id from notifications where event_id = ?", UUID.class, event))
                .isEqualTo(to);
        assertThat(deadLetters()).isEmpty();
    }

    @Test
    void copiesHandledAtTheSameMomentGiveOneNotification() throws Exception {
        long event = NEXT_ID.incrementAndGet();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> copies = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                copies.add(pool.submit(() -> notifications.handle(event(event, to))));
            }
            for (Future<?> copy : copies) {
                copy.get();
            }
        }
        assertThat(count(event)).isEqualTo(1);
    }

    @Test
    void aMessageThatCanNeverWorkIsPutAsideAndTheNextOneIsHandled() {
        String unreadable = "not an event";
        String unknownAccount = event(NEXT_ID.incrementAndGet(), UUID.randomUUID());
        long good = NEXT_ID.incrementAndGet();
        send(unreadable);
        send(unknownAccount);
        send(event(good, to));

        awaitNotification(good);
        assertThat(deadLetters()).extracting(ConsumerRecord::value).containsExactly(unreadable, unknownAccount);
        assertThat(deadLetters().getFirst().headers().lastHeader("kafka_dlt-exception-message")).isNotNull();
    }

    @Test
    void aDatabaseProblemOnlyDelaysTheEvent() throws Exception {
        long event = NEXT_ID.incrementAndGet();
        jdbc.execute("alter table notifications rename to notifications_away");
        try {
            send(event(event, to));
            Thread.sleep(2_000);
        } finally {
            jdbc.execute("alter table notifications_away rename to notifications");
        }
        awaitNotification(event);
        assertThat(deadLetters()).isEmpty();
    }

    @Test
    void ifSavingTheNotificationFailsTheEventIsNotMarkedAsHandled() {
        long event = NEXT_ID.incrementAndGet();
        assertThatThrownBy(() -> notifications.handle(event(event, UUID.randomUUID())))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Long.class, event))
                .isZero();

        notifications.handle(event(event, to));
        assertThat(count(event)).isEqualTo(1);
    }

    private String event(long id, UUID receiver) {
        return """
                {"eventId": %d, "schemaVersion": 1, "type": "TransferPosted", "transactionId": "%s",
                 "accountIds": ["%s", "%s"], "amountPaise": 300, "occurredAt": "2027-01-20T10:15:30Z"}"""
                .formatted(id, UUID.randomUUID(), from, receiver);
    }

    private void send(String json) {
        kafka.send(EventTopics.EVENTS, from.toString(), json).join();
    }

    private void awaitNotification(long event) {
        await().atMost(Duration.ofSeconds(40)).until(() -> count(event) == 1);
    }

    private long count(long event) {
        return jdbc.queryForObject("select count(*) from notifications where event_id = ?", Long.class, event);
    }

    /** This test's dead letters: those with its sending account as the key. */
    private List<ConsumerRecord<String, String>> deadLetters() {
        Map<String, Object> settings = Map.of("bootstrap.servers", broker.getBootstrapServers(),
                "key.deserializer", StringDeserializer.class, "value.deserializer", StringDeserializer.class);
        TopicPartition partition = new TopicPartition(EventTopics.DEAD_LETTERS, 0);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(settings)) {
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            long end = consumer.endOffsets(List.of(partition)).get(partition);
            List<ConsumerRecord<String, String>> letters = new ArrayList<>();
            while (consumer.position(partition) < end) {
                consumer.poll(Duration.ofMillis(200)).forEach(letters::add);
            }
            return letters.stream().filter(letter -> from.toString().equals(letter.key())).toList();
        }
    }

    /** Asking first whether it exists isn't reliable: Kafka can take a moment to list a new topic. */
    private static void createIfMissing(Admin admin, NewTopic topic) throws Exception {
        try {
            admin.createTopics(List.of(topic)).all().get();
        } catch (ExecutionException exception) {
            if (!(exception.getCause() instanceof TopicExistsException)) {
                throw exception;
            }
        }
    }
}
