package com.sakshigautam.ledger.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LiveNumbersTest {

    private static final long STEP = Duration.ofSeconds(LiveNumbers.STEP_SECONDS).toNanos();

    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    private final Counter posted = Counter.builder("ledger.transfers").tag("result", "posted").register(registry);
    private final Timer latency = Timer.builder("ledger.transfer.latency").publishPercentileHistogram()
            .minimumExpectedValue(Duration.ofMillis(1)).maximumExpectedValue(Duration.ofSeconds(10)).register(registry);
    private final LiveNumbers numbers = new LiveNumbers(registry, Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC));
    private long steps;

    @Test
    void turnsCountersIntoRatesPerSecond() {
        sample();
        posted.increment(50);
        sample();
        assertThat(last().posted()).isEqualTo(10);   // 50 in 5 s
        sample();
        assertThat(last().posted()).isEqualTo(5);    // 50 in 10 s
        sample();
        sample();
        assertThat(last().posted()).isZero();        // out of the window
    }

    @Test
    void findsPercentilesOfTheLastMomentsOnly() {
        latency.record(Duration.ofSeconds(9));       // long ago
        sample();
        for (int i = 0; i < 99; i++) {
            latency.record(Duration.ofMillis(20));
        }
        latency.record(Duration.ofMillis(900));
        sample();
        assertThat(last().p50()).isCloseTo(20, within(4.0));
        assertThat(last().p95()).isCloseTo(20, within(4.0));
        assertThat(numbers.now().posted()).isZero();
    }

    @Test
    void saysNothingWhereNothingWasMeasured() {
        sample();
        sample();
        assertThat(last().p95()).isNull();
        assertThat(last().lagP95()).isNull();
        assertThat(numbers.now().mismatches()).isNull();
    }

    @Test
    void slowerThanTheLastBucketStillHasAnAnswer() {
        sample();
        latency.record(Duration.ofMinutes(5));
        sample();
        assertThat(last().p95()).isBetween(9_000.0, 11_000.0);
    }

    @Test
    void keepsFifteenMinutes() {
        for (int i = 0; i < LiveNumbers.KEPT + 20; i++) {
            sample();
        }
        assertThat(numbers.after(0)).hasSize(180);
        assertThat(numbers.after(1_000)).isEmpty();
    }

    private void sample() {
        numbers.sample(++steps * STEP);
    }

    private LiveNumbers.Point last() {
        return numbers.after(0).getLast();
    }
}
