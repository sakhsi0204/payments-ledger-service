package com.sakshigautam.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OutboxPublisherTest {

    @Test
    void theDelayDoublesUpToAMinute() {
        assertThat(IntStream.rangeClosed(1, 9).mapToObj(i -> OutboxPublisher.delayAfter(i).toSeconds()))
                .containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L, 60L);
        assertThat(OutboxPublisher.delayAfter(1_000_000)).hasMinutes(1);
    }
}
