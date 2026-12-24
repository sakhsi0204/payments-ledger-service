package com.sakshigautam.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.bucket4j.TimeMeter;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

    private static final UUID CLIENT = UUID.randomUUID();

    /** Moves only when told to. */
    private static class TestClock implements TimeMeter {
        long nanos;

        @Override
        public long currentTimeNanos() {
            return nanos;
        }

        @Override
        public boolean isWallClockBased() {
            return false;
        }

        void pass(Duration time) {
            nanos += time.toNanos();
        }
    }

    private final TestClock clock = new TestClock();
    private final RateLimiter limiter = new RateLimiter(clock);

    @Test
    void aMinutesWorthCanBeUsedAtOnceAndThenItRefillsSteadily() {
        assertThat(allowed(CLIENT, 60, 100)).isEqualTo(60);
        assertThat(limiter.tryRequest(CLIENT, 60)).isEqualTo(Duration.ofSeconds(1));

        clock.pass(Duration.ofMillis(999));
        assertThat(allowed(CLIENT, 60, 1)).isZero();
        clock.pass(Duration.ofMillis(1));
        assertThat(allowed(CLIENT, 60, 5)).isEqualTo(1);
        clock.pass(Duration.ofSeconds(10));
        assertThat(allowed(CLIENT, 60, 100)).isEqualTo(10);
    }

    @Test
    void unusedRequestsDoNotPileUp() {
        allowed(CLIENT, 60, 1);
        clock.pass(Duration.ofHours(5));
        assertThat(allowed(CLIENT, 60, 1_000)).isEqualTo(60);
    }

    @Test
    void clientsDoNotShareALimit() {
        allowed(CLIENT, 5, 10);
        assertThat(allowed(UUID.randomUUID(), 5, 10)).isEqualTo(5);
    }

    @Test
    void aNewLimitCountsAtOnce() {
        allowed(CLIENT, 5, 10);
        assertThat(allowed(CLIENT, 8, 10)).isEqualTo(8);
    }

    private long allowed(UUID client, int limit, int requests) {
        long allowed = 0;
        for (int i = 0; i < requests; i++) {
            if (limiter.tryRequest(client, limit).isZero()) {
                allowed++;
            }
        }
        return allowed;
    }
}
