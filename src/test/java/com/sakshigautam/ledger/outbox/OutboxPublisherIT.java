package com.sakshigautam.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.transfer.TransferService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/** The background job is off in tests, so each test decides who publishes and when. */
@IntegrationTest
@Timeout(value = 90, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OutboxPublisherIT {

    @Autowired
    OutboxPublisher publisher;

    @Autowired
    EventSender kafka;

    @Autowired
    KafkaContainer broker;

    @Autowired
    TransferService transfers;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    JdbcClient jdbcClient;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate inTransaction;

    @Autowired
    JsonMapper json;

    @Autowired
    OutboxMetrics metrics;

    @Autowired
    MeterRegistry registry;

    UUID receiver;

    @BeforeEach
    void startWithAnEmptyOutbox() {
        receiver = ledger.accountWith(0);
        jdbc.update("update outbox_events set published_at = now() where published_at is null and dead_lettered_at is null");
        assertThat(kafka.isReady()).isTrue();
    }

    @Test
    void aTransferReachesKafka() {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);
        UUID transfer = transfers.transfer(ledger.customer.client(), from, to, 300, null).id();

        assertThat(publishAll(publisher)).isEqualTo(2);

        List<ConsumerRecord<String, String>> received = received(EventTopics.EVENTS, Set.of(from.toString()));
        assertThat(received).extracting(event -> JsonPath.<String>read(event.value(), "$.type"))
                .containsExactly("DepositPosted", "TransferPosted");
        Map<String, Object> event = JsonPath.read(received.getLast().value(), "$");
        long id = jdbc.queryForObject("select id from outbox_events where transaction_id = ?", Long.class, transfer);
        assertThat(((Number) event.get("eventId")).longValue()).isEqualTo(id);
        assertThat(event).containsEntry("transactionId", transfer.toString()).containsEntry("amountPaise", 300)
                .containsEntry("accountIds", List.of(from.toString(), to.toString()))
                .containsEntry("schemaVersion", 1).containsKey("occurredAt");
        assertThat(state(id)).isEqualTo("sent, attempts 1");
    }

    @Test
    void severalWorkersSendEachEventOnceAndInOrder() throws Exception {
        List<UUID> keys = Stream.generate(this::newKey).limit(20).toList();
        List<Long> events = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            events.add(addEvent(keys.get(i % 3 == 0 ? 0 : i % 20)));   // the first key is a busy one
        }
        Set<Integer> busyWorkers = ConcurrentHashMap.newKeySet();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(5)) {
            List<Future<?>> workers = new ArrayList<>();
            for (int w = 0; w < 5; w++) {
                int worker = w;
                OutboxPublisher own = publisherWith(kafka);
                workers.add(pool.submit(() -> {
                    start.await();
                    while (unsent() > 0) {
                        if (own.publishBatch() > 0) {
                            busyWorkers.add(worker);
                        }
                    }
                    return null;
                }));
            }
            // New events keep arriving while the workers are busy.
            start.countDown();
            for (int i = 0; i < 200; i++) {
                events.add(addEvent(keys.get(i % 20)));
            }
            for (Future<?> worker : workers) {
                worker.get();
            }
        }
        publishAll(publisher);

        Map<String, List<Long>> received = received(EventTopics.EVENTS,
                keys.stream().map(UUID::toString).collect(Collectors.toSet())).stream()
                .collect(Collectors.groupingBy(ConsumerRecord::key, Collectors.mapping(
                        OutboxPublisherIT::eventId, Collectors.toList())));
        assertThat(received.values().stream().flatMap(List::stream)).containsExactlyInAnyOrderElementsOf(events);
        assertThat(received.values()).allSatisfy(ids -> assertThat(ids).isSorted());
        assertThat(busyWorkers).hasSizeGreaterThan(1);
    }

    @Test
    void aFailedEventHoldsBackOnlyItsOwnKey() {
        UUID key = newKey();
        long first = addEvent(key);
        long second = addEvent(key);
        long third = addEvent(key);
        long other = addEvent(newKey());
        TestSender sender = new TestSender();
        sender.failing.add(second);
        OutboxPublisher own = publisherWith(sender);

        assertThat(publishAll(own)).isEqualTo(2);
        assertThat(sender.sent).containsExactlyInAnyOrder(first, other);
        assertThat(state(second)).isEqualTo("waiting, attempts 1");
        assertThat(state(third)).isEqualTo("due, attempts 0");

        sender.failing.clear();
        assertThat(publishAll(own)).as("not before the delay is over").isZero();
        endDelay(second);
        assertThat(publishAll(own)).isEqualTo(2);
        assertThat(sender.sent).endsWith(second, third);
    }

    @Test
    void afterTenFailuresAnEventBecomesADeadLetter() {
        double deadLetters = registry.get("ledger.outbox.dead.letters").counter().count();
        UUID key = newKey();
        long broken = addEvent(key);
        long next = addEvent(key);
        TestSender sender = new TestSender();
        sender.failing.add(broken);
        OutboxPublisher own = publisherWith(sender);

        for (int attempt = 1; attempt < OutboxPublisher.MAX_ATTEMPTS; attempt++) {
            assertThat(own.publishBatch()).isZero();
            endDelay(broken);
        }
        assertThat(state(broken)).isEqualTo("due, attempts 9");
        assertThat(sender.sent).isEmpty();

        assertThat(publishAll(own)).isEqualTo(2);

        assertThat(state(broken)).isEqualTo("dead letter, attempts 10");
        assertThat(registry.get("ledger.outbox.dead.letters").counter().count()).isEqualTo(deadLetters + 1);
        assertThat(sender.sent).containsExactly(next);
        List<ConsumerRecord<String, String>> letters = received(EventTopics.DEAD_LETTERS, Set.of(key.toString()));
        assertThat(letters).extracting(OutboxPublisherIT::eventId).containsExactly(broken);
        assertThat(new String(letters.getFirst().headers().lastHeader(KafkaEventSender.REASON_HEADER).value(),
                StandardCharsets.UTF_8)).contains("can't send this");
    }

    @Test
    void metricsShowTheLagAndTheOldestUnsentEvent() {
        metrics.refresh();
        assertThat(oldestUnsentSeconds()).isZero();
        long event = addEvent(newKey());
        jdbc.update("update outbox_events set created_at = now() - interval '1 minute' where id = ?", event);
        metrics.refresh();
        assertThat(oldestUnsentSeconds()).isBetween(55.0, 90.0);

        Timer lag = registry.get("ledger.outbox.lag").timer();
        long sent = lag.count();
        double seconds = lag.totalTime(TimeUnit.SECONDS);
        publishAll(publisher);
        assertThat(lag.count()).isEqualTo(sent + 1);
        assertThat(lag.totalTime(TimeUnit.SECONDS) - seconds).isBetween(55.0, 90.0);
        metrics.refresh();
        assertThat(oldestUnsentSeconds()).isZero();
    }

    @Test
    void anOutageNeverCostsAnEvent() {
        long event = addEvent(newKey());
        TestSender sender = new TestSender();
        sender.down = true;
        OutboxPublisher own = publisherWith(sender);
        for (int attempt = 1; attempt <= 15; attempt++) {
            assertThat(own.publishBatch()).isZero();
            endDelay(event);
        }

        sender.down = false;
        assertThat(publishAll(own)).isEqualTo(1);
        assertThat(sender.sent).containsExactly(event);
        assertThat(state(event)).isEqualTo("sent, attempts 16");
    }

    @Test
    void anEventIsSentAgainIfTheAppStopsBeforeMarkingIt() {
        long event = addEvent(newKey());
        TestSender sender = new TestSender();
        OutboxPublisher own = publisherWith(sender);

        assertThatThrownBy(() -> inTransaction.execute(status -> {
            own.publishBatch();
            throw new IllegalStateException("crash");
        })).hasMessage("crash");
        assertThat(state(event)).isEqualTo("due, attempts 0");

        publishAll(own);
        assertThat(sender.sent).containsExactly(event, event);
    }

    /** Remembers what was sent, and fails on request. Dead letters go to the real Kafka. */
    private class TestSender implements EventSender {
        final List<Long> sent = new CopyOnWriteArrayList<>();
        final Set<Long> failing = new HashSet<>();
        boolean down;

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void send(EventMessage event) {
            if (down || failing.contains(event.id())) {
                throw new IllegalStateException("can't send this");
            }
            sent.add(event.id());
        }

        @Override
        public void sendToDeadLetters(EventMessage event, Exception reason) throws Exception {
            if (down) {
                throw new IllegalStateException("down");
            }
            kafka.sendToDeadLetters(event, reason);
        }
    }

    private OutboxPublisher publisherWith(EventSender sender) {
        return new OutboxPublisher(jdbcClient, inTransaction, sender, json, metrics);
    }

    private static int publishAll(OutboxPublisher publisher) {
        return IntStream.generate(publisher::publishBatch).takeWhile(done -> done > 0).sum();
    }

    /** An account that can send money. Its events share a key; the one of its first deposit is already sent. */
    private double oldestUnsentSeconds() {
        return registry.get("ledger.outbox.oldest.unsent").gauge().value();
    }

    private UUID newKey() {
        UUID account = ledger.accountWith(1_000);
        jdbc.update("update outbox_events set published_at = now() where aggregate_id = ?", account);
        return account;
    }

    /** Makes a real transfer and returns the ID of its event. */
    private long addEvent(UUID key) {
        UUID transfer = transfers.transfer(ledger.customer.client(), key, receiver, 1, null).id();
        return jdbc.queryForObject("select id from outbox_events where transaction_id = ?", Long.class, transfer);
    }

    private void endDelay(long event) {
        jdbc.update("update outbox_events set next_attempt_at = now() where id = ?", event);
    }

    private long unsent() {
        return jdbc.queryForObject(
                "select count(*) from outbox_events where published_at is null and dead_lettered_at is null", Long.class);
    }

    private String state(long event) {
        return jdbc.queryForObject("""
                select case when published_at is not null then 'sent' when dead_lettered_at is not null then 'dead letter'
                    when next_attempt_at > now() then 'waiting' else 'due' end || ', attempts ' || attempts
                from outbox_events where id = ?""", String.class, event);
    }

    /** Reads a topic from its beginning to its current end. */
    private List<ConsumerRecord<String, String>> received(String topic, Set<String> keys) {
        Map<String, Object> settings = Map.of("bootstrap.servers", broker.getBootstrapServers(),
                "key.deserializer", StringDeserializer.class, "value.deserializer", StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(settings)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            List<ConsumerRecord<String, String>> records = new ArrayList<>();
            while (ends.entrySet().stream().anyMatch(end -> consumer.position(end.getKey()) < end.getValue())) {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
            return records.stream().filter(event -> keys.contains(event.key())).toList();
        }
    }

    private static long eventId(ConsumerRecord<String, String> event) {
        return JsonPath.<Number>read(event.value(), "$.eventId").longValue();
    }
}
