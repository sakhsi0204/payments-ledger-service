package com.sakshigautam.ledger.security;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Limits how many requests each client can make. A client has a bucket of tokens, and each request
 * takes one. A full bucket holds a minute's worth, and it refills steadily, so a client can use its
 * whole minute at once but then has to slow down.
 *
 * <p>The buckets are in memory: several servers would each count on their own.
 */
@Component
class RateLimiter {

    /** The limit is part of the key, so changing a client's limit gives it a new bucket. */
    private record Limit(UUID clientId, int requestsPerMinute) {
    }

    // Only known clients get a bucket, so strangers can't fill the memory with made-up keys.
    private final ConcurrentMap<Limit, Bucket> buckets = new ConcurrentHashMap<>();
    private final TimeMeter clock;

    @Autowired
    RateLimiter() {
        this(TimeMeter.SYSTEM_MILLISECONDS);
    }

    RateLimiter(TimeMeter clock) {
        this.clock = clock;
    }

    /** Returns zero if the request may go ahead, otherwise how long to wait before the next one. */
    Duration tryRequest(UUID clientId, int requestsPerMinute) {
        ConsumptionProbe probe = buckets.computeIfAbsent(new Limit(clientId, requestsPerMinute), this::newBucket)
                .tryConsumeAndReturnRemaining(1);
        return probe.isConsumed() ? Duration.ZERO : Duration.ofNanos(probe.getNanosToWaitForRefill());
    }

    private Bucket newBucket(Limit limit) {
        return Bucket.builder().withCustomTimePrecision(clock)
                .addLimit(bandwidth -> bandwidth.capacity(limit.requestsPerMinute())
                        .refillGreedy(limit.requestsPerMinute(), Duration.ofMinutes(1)))
                .build();
    }
}
