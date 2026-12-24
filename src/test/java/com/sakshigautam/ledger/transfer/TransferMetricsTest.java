package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class TransferMetricsTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final TransferMetrics metrics = new TransferMetrics(registry);

    @Test
    void countsEachResultOnce() {
        metrics.record(() -> ResponseEntity.status(201).body("{}"));
        assertCounts(1, 0, 0, 0);
        metrics.record(() -> ResponseEntity.status(422).body("{}"));
        assertCounts(1, 1, 0, 0);
        fail(new LedgerException(ErrorCode.CONCURRENT_UPDATE, "busy"));
        assertCounts(1, 1, 1, 0);
        fail(new LedgerException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "reused"));
        assertCounts(1, 2, 1, 0);
        fail(new IllegalStateException("database down"));
        assertCounts(1, 2, 1, 1);
    }

    @Test
    void repeatsAreNotTransfers() {
        metrics.record(() -> ResponseEntity.status(201).header("Idempotent-Replayed", "true").body("{}"));
        assertCounts(0, 0, 0, 0);
    }

    private void fail(RuntimeException failure) {
        assertThatThrownBy(() -> metrics.record(() -> {
            throw failure;
        })).isSameAs(failure);
    }

    private void assertCounts(int posted, int refused, int conflict, int error) {
        assertThat(count("posted")).isEqualTo(posted);
        assertThat(count("refused")).isEqualTo(refused);
        assertThat(count("conflict")).isEqualTo(conflict);
        assertThat(count("error")).isEqualTo(error);
        assertThat(registry.get("ledger.transfer.latency").timer().count())
                .isEqualTo(posted + refused + conflict + error);
    }

    private double count(String result) {
        return registry.get("ledger.transfers").tag("result", result).counter().count();
    }
}
