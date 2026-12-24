package com.sakshigautam.ledger.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** How quickly events leave the outbox. */
@Component
class OutboxMetrics {

    private final JdbcClient jdbc;
    private final Timer lag;
    private final Counter deadLetters;
    private volatile double oldestUnsentSeconds = Double.NaN;

    OutboxMetrics(JdbcClient jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        lag = Timer.builder("ledger.outbox.lag").description("Time from a money movement to its event being sent")
                .publishPercentileHistogram().minimumExpectedValue(Duration.ofMillis(1))
                .maximumExpectedValue(Duration.ofMinutes(5)).register(metrics);
        deadLetters = Counter.builder("ledger.outbox.dead.letters").description("Events given up on after 10 attempts")
                .register(metrics);
        Gauge.builder("ledger.outbox.oldest.unsent", () -> oldestUnsentSeconds).baseUnit("seconds")
                .description("Age of the oldest event still waiting to be sent; 0 if there is none").register(metrics);
    }

    void record(List<Duration> lags, int newDeadLetters) {
        lags.forEach(lag::record);
        deadLetters.increment(newDeadLetters);
    }

    /** The lag is known only once an event is sent, so during an outage only this age shows the problem. */
    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    void refresh() {
        oldestUnsentSeconds = jdbc.sql("""
                select created_at from outbox_events
                where published_at is null and dead_lettered_at is null order by id limit 1""")
                .query(OffsetDateTime.class).optional()
                .map(created -> Math.max(0, Duration.between(created.toInstant(), Instant.now()).toMillis() / 1_000.0))
                .orElse(0.0);
    }
}
