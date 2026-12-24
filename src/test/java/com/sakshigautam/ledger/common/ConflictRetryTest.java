package com.sakshigautam.ledger.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

class ConflictRetryTest {

    private static final RuntimeException CONFLICT = new OptimisticLockingFailureException("conflict");

    private final AtomicInteger attempts = new AtomicInteger();
    private final MeterRegistry metrics = new SimpleMeterRegistry();

    @Test
    void aConflictIsTriedAgain() {
        assertThat(runFailing(LockingStrategy.OPTIMISTIC, 3, CONFLICT)).isEqualTo("saved");
        assertThat(attempts).hasValue(4);
        assertThat(metrics.get("ledger.lock.retries").counter().count()).isEqualTo(3);
    }

    @Test
    void givesUpAfterThreeRetries() {
        assertThatExceptionOfType(LedgerException.class)
                .isThrownBy(() -> runFailing(LockingStrategy.OPTIMISTIC, 4, CONFLICT))
                .satisfies(exception -> assertThat(exception.code()).isEqualTo(ErrorCode.CONCURRENT_UPDATE));
        assertThat(attempts).hasValue(4);
        assertThat(metrics.get("ledger.lock.retries").counter().count()).isEqualTo(3);
    }

    @Test
    void aDuplicateOneTimeActionIsTriedAgainButOtherBrokenRulesAreNot() {
        assertThat(runFailing(LockingStrategy.OPTIMISTIC, 1, violation("23505"))).isEqualTo("saved");
        assertThat(attempts).hasValue(2);

        attempts.set(0);
        RuntimeException checkFailed = violation("23514");
        assertThatThrownBy(() -> runFailing(LockingStrategy.OPTIMISTIC, 1, checkFailed)).isSameAs(checkFailed);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void refusalsAreFinal() {
        RuntimeException refusal = new LedgerException(ErrorCode.INSUFFICIENT_FUNDS, "no");
        assertThatThrownBy(() -> runFailing(LockingStrategy.OPTIMISTIC, 1, refusal)).isSameAs(refusal);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void rowLockingNeverRetries() {
        assertThatThrownBy(() -> runFailing(LockingStrategy.ROW, 1, CONFLICT)).isSameAs(CONFLICT);
        assertThat(attempts).hasValue(1);
    }

    private String runFailing(LockingStrategy strategy, int failures, RuntimeException failure) {
        return new ConflictRetry(new LedgerProperties(1, 1, strategy, 1), metrics).run(() -> {
            if (attempts.incrementAndGet() <= failures) {
                throw failure;
            }
            return "saved";
        });
    }

    private static RuntimeException violation(String sqlState) {
        return new DataIntegrityViolationException("violation", new SQLException("violation", sqlState));
    }
}
