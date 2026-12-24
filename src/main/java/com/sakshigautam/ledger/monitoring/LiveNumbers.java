package com.sakshigautam.ledger.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The last 15 minutes of the app's own metrics, for the charts on the front page. They are the same
 * numbers Grafana shows, kept in memory, so the page works where there is no Prometheus.
 */
@Component
@ConditionalOnProperty("ledger.public-metrics")
class LiveNumbers {

    static final int STEP_SECONDS = 5;
    static final int KEPT = 15 * 60 / STEP_SECONDS;
    /** Rates cover three steps: smooth enough to read, quick enough to see your own transfer. */
    static final int WINDOW = 3;

    /** One moment. Rates are per second and times in milliseconds; null means nothing was measured. */
    record Point(long time, double posted, double refused, double failed, Double p50, Double p95, Double p99,
            double requests, double retries, double replays, Double lagP95) {
    }

    /** Totals since the app started, and the current state. */
    record Now(long posted, long refused, long replays, long deadLetters, Double mismatches, Double oldestUnsentSeconds) {
    }

    /** The counters as they stood at one moment; two of these make a rate. */
    private record Reading(long nanos, double posted, double refused, double failed, double requests, double retries,
            double replays, CountAtBucket[] latency, CountAtBucket[] lag) {
    }

    private final MeterRegistry metrics;
    private final Clock clock;
    private final Deque<Reading> readings = new ArrayDeque<>();
    private final Deque<Point> points = new ArrayDeque<>();

    @Autowired
    LiveNumbers(PrometheusMeterRegistry metrics) {
        this(metrics, Clock.systemUTC());
    }

    LiveNumbers(MeterRegistry metrics, Clock clock) {
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedRate = STEP_SECONDS, timeUnit = TimeUnit.SECONDS)
    void sample() {
        sample(System.nanoTime());
    }

    synchronized void sample(long nanos) {
        Reading now = new Reading(nanos, transfers("posted"), transfers("refused"),
                transfers("conflict") + transfers("error"), apiRequests(), count("ledger.lock.retries"),
                count("ledger.idempotent.replays"), buckets("ledger.transfer.latency"), buckets("ledger.outbox.lag"));
        if (!readings.isEmpty()) {
            points.add(between(readings.getFirst(), now));
        }
        readings.add(now);
        if (readings.size() > WINDOW) {
            readings.removeFirst();
        }
        if (points.size() > KEPT) {
            points.removeFirst();
        }
    }

    synchronized List<Point> after(long time) {
        return points.stream().filter(point -> point.time() > time).toList();
    }

    Now now() {
        return new Now((long) transfers("posted"), (long) transfers("refused"), (long) count("ledger.idempotent.replays"),
                (long) count("ledger.outbox.dead.letters"), gauge("ledger.reconciliation.mismatches"),
                gauge("ledger.outbox.oldest.unsent"));
    }

    private Point between(Reading before, Reading now) {
        double seconds = (now.nanos - before.nanos) / 1e9;
        return new Point(clock.millis(), (now.posted - before.posted) / seconds, (now.refused - before.refused) / seconds,
                (now.failed - before.failed) / seconds, quantile(0.5, before.latency, now.latency),
                quantile(0.95, before.latency, now.latency), quantile(0.99, before.latency, now.latency),
                (now.requests - before.requests) / seconds, (now.retries - before.retries) / seconds,
                (now.replays - before.replays) / seconds, quantile(0.95, before.lag, now.lag));
    }

    /** Like Prometheus' histogram_quantile: finds the bucket, then assumes its values are spread evenly. */
    static Double quantile(double q, CountAtBucket[] before, CountAtBucket[] now) {
        if (now.length == 0 || before.length != now.length) {
            return null;
        }
        double total = now[now.length - 1].count() - before[now.length - 1].count();
        if (total <= 0) {
            return null;
        }
        double rank = q * total;
        double lowerBound = 0;
        double lowerCount = 0;
        for (int i = 0; i < now.length; i++) {
            double count = now[i].count() - before[i].count();
            double bound = now[i].bucket(TimeUnit.MILLISECONDS);
            if (count >= rank) {
                return Double.isInfinite(bound) ? lowerBound
                        : lowerBound + (bound - lowerBound) * (rank - lowerCount) / (count - lowerCount);
            }
            lowerBound = bound;
            lowerCount = count;
        }
        return lowerBound;
    }

    private double transfers(String result) {
        Counter counter = metrics.find("ledger.transfers").tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    private double count(String name) {
        Counter counter = metrics.find(name).counter();
        return counter == null ? 0 : counter.count();
    }

    /** Only the API: loading this page and reading its charts would hide the real traffic. */
    private double apiRequests() {
        return metrics.find("http.server.requests").tag("uri", uri -> uri.startsWith("/api/")).timers().stream()
                .mapToLong(Timer::count).sum();
    }

    private Double gauge(String name) {
        Gauge gauge = metrics.find(name).gauge();
        return gauge == null || Double.isNaN(gauge.value()) ? null : gauge.value();
    }

    /** How many values were at most this long, for each bucket; the last one counts them all. */
    private CountAtBucket[] buckets(String name) {
        Timer timer = metrics.find(name).timer();
        if (timer == null) {
            return new CountAtBucket[0];
        }
        CountAtBucket[] counts = timer.takeSnapshot().histogramCounts();
        CountAtBucket[] all = Arrays.copyOf(counts, counts.length + 1);
        all[counts.length] = new CountAtBucket(Double.POSITIVE_INFINITY, timer.count());
        return all;
    }
}
