package com.sakshigautam.ledger.outbox;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sends unsent events and marks them, in one database transaction. After a crash in between, the mark
 * is missing and the event is sent again: an event is never lost, but can arrive twice.
 *
 * <p>Several servers can do this at once. Whoever locks the oldest unsent event of a key owns that key
 * until the end of its transaction, so events with the same key are always sent one by one, in order.
 */
@Component
class OutboxPublisher {

    static final int MAX_ATTEMPTS = 10;
    private static final int KEYS_PER_BATCH = 50;
    private static final int EVENTS_PER_KEY = 100;
    private static final Duration LONGEST_DELAY = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private record Unsent(long id, UUID key, String payload, int attempts, Instant createdAt) {
    }

    /** What became of some events of one key. Events after a failed one are not in here: they must wait. */
    private static final class Outcome {
        final List<Long> sent = new ArrayList<>();
        final List<Duration> lags = new ArrayList<>();
        final List<Long> deadLettered = new ArrayList<>();
        Unsent failed;
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate inTransaction;
    private final EventSender sender;
    private final JsonMapper json;
    private final OutboxMetrics metrics;

    OutboxPublisher(JdbcClient jdbc, TransactionTemplate inTransaction, EventSender sender, JsonMapper json,
            OutboxMetrics metrics) {
        this.jdbc = jdbc;
        this.inTransaction = inTransaction;
        this.sender = sender;
        this.json = json;
        this.metrics = metrics;
    }

    /** Returns how many events are done with; 0 means there is nothing to send right now. */
    int publishBatch() {
        List<Outcome> outcomes = inTransaction.execute(status -> {
            List<Outcome> results = sendAll(claim().values());
            results.forEach(this::save);
            return results;
        });
        int done = 0;
        for (Outcome outcome : outcomes) {
            metrics.record(outcome.lags, outcome.deadLettered.size());
            done += outcome.sent.size() + outcome.deadLettered.size();
        }
        return done;
    }

    private Map<UUID, List<Unsent>> claim() {
        // The oldest unsent event of each key, unless it is waiting for its next attempt or another
        // server has it. A later event of the same key never qualifies.
        List<Long> oldest = jdbc.sql("""
                select e.id from outbox_events e
                where e.published_at is null and e.dead_lettered_at is null and e.next_attempt_at <= now()
                  and not exists (select 1 from outbox_events earlier
                                  where earlier.aggregate_id = e.aggregate_id and earlier.id < e.id
                                    and earlier.published_at is null and earlier.dead_lettered_at is null)
                order by e.id
                limit :keys
                for update of e skip locked""")
                .param("keys", KEYS_PER_BATCH)
                .query(Long.class).list();
        if (oldest.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("""
                select e.id, e.aggregate_id, e.payload, e.attempts, e.created_at
                from outbox_events oldest cross join lateral (
                    select * from outbox_events
                    where aggregate_id = oldest.aggregate_id and published_at is null and dead_lettered_at is null
                    order by id limit :events) e
                where oldest.id in (:oldest)
                order by e.id""")
                .param("oldest", oldest).param("events", EVENTS_PER_KEY)
                .query((row, number) -> new Unsent(row.getLong("id"), row.getObject("aggregate_id", UUID.class),
                        row.getString("payload"), row.getInt("attempts"),
                        row.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list().stream().collect(Collectors.groupingBy(Unsent::key, LinkedHashMap::new, Collectors.toList()));
    }

    /** Different keys at the same time, so one slow or failing key doesn't hold up the others. */
    private List<Outcome> sendAll(Collection<List<Unsent>> keys) {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Outcome>> tasks = keys.stream()
                    .map(events -> (Callable<Outcome>) () -> sendInOrder(events)).toList();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> task : threads.invokeAll(tasks)) {
                outcomes.add(task.get());
            }
            return outcomes;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped while sending events", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Could not send events", exception.getCause());
        }
    }

    private Outcome sendInOrder(List<Unsent> events) {
        Outcome outcome = new Outcome();
        for (Unsent event : events) {
            EventMessage message = toMessage(event);
            try {
                sender.send(message);
                outcome.sent.add(event.id());
                outcome.lags.add(Duration.between(event.createdAt(), Instant.now()));
            } catch (Exception failure) {
                if (event.attempts() + 1 < MAX_ATTEMPTS || !deadLetter(message, failure)) {
                    log.warn("Event {} could not be sent, attempt {}: {}", event.id(), event.attempts() + 1,
                            failure.toString());
                    outcome.failed = event;
                    break;
                }
                outcome.deadLettered.add(event.id());
            }
        }
        return outcome;
    }

    /** False if this fails too, as it does while Kafka is down: then the event is kept and tried again. */
    private boolean deadLetter(EventMessage message, Exception reason) {
        try {
            sender.sendToDeadLetters(message, reason);
            log.error("Event {} failed {} times and is now a dead letter", message.id(), MAX_ATTEMPTS, reason);
            return true;
        } catch (Exception failure) {
            return false;
        }
    }

    private EventMessage toMessage(Unsent event) {
        ObjectNode payload = (ObjectNode) json.readTree(event.payload());
        payload.put("eventId", event.id());
        return new EventMessage(event.id(), event.key().toString(), json.writeValueAsString(payload));
    }

    private void save(Outcome outcome) {
        if (!outcome.sent.isEmpty()) {
            jdbc.sql("update outbox_events set published_at = clock_timestamp(), attempts = attempts + 1 where id in (:ids)")
                    .param("ids", outcome.sent).update();
        }
        if (!outcome.deadLettered.isEmpty()) {
            jdbc.sql("update outbox_events set dead_lettered_at = clock_timestamp(), attempts = attempts + 1 where id in (:ids)")
                    .param("ids", outcome.deadLettered).update();
        }
        if (outcome.failed != null) {
            int attempts = outcome.failed.attempts() + 1;
            jdbc.sql("""
                    update outbox_events set attempts = :attempts,
                        next_attempt_at = clock_timestamp() + make_interval(secs => :delay) where id = :id""")
                    .param("attempts", attempts).param("delay", delayAfter(attempts).toSeconds())
                    .param("id", outcome.failed.id()).update();
        }
    }

    /** 1, 2, 4, 8, 16, 32 seconds, then a minute each time: about 4 minutes for all 10 attempts. */
    static Duration delayAfter(int attempts) {
        Duration delay = Duration.ofSeconds(1L << Math.min(attempts - 1, 10));
        return delay.compareTo(LONGEST_DELAY) < 0 ? delay : LONGEST_DELAY;
    }
}
