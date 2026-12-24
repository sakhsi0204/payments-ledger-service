package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.common.ConflictRetry;
import com.sakshigautam.ledger.common.LedgerProperties;
import com.sakshigautam.ledger.common.LockingStrategy;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Shows that the setting really changes how a conflict is handled, and that both ways end the same. */
@IntegrationTest
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LockingStrategyIT {

    @Autowired
    LedgerProperties settings;

    @Autowired
    ConflictRetry retry;

    @Autowired
    TransferService transfers;

    @Autowired
    TransactionTemplate inTransaction;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void theSecondTransferWaitsOrRetries() throws Exception {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch secondStarted = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> second = inTransaction.execute(status -> {
                transfers.transfer(ledger.customer.client(), from, to, 600, null);
                status.flush();   // the first transfer now holds both rows, but isn't committed
                Future<?> running = pool.submit(() -> retry.run(() -> inTransaction.execute(inner -> {
                    attempts.incrementAndGet();
                    secondStarted.countDown();
                    return transfers.transfer(ledger.customer.client(), from, to, 300, null);
                })));
                awaitBlockedTransfer(secondStarted);
                return running;
            });
            second.get();
        }

        assertThat(attempts).hasValue(settings.lockingStrategy() == LockingStrategy.ROW ? 1 : 2);
        assertThat(ledger.balance(from)).isEqualTo(100);
        assertThat(ledger.balance(to)).isEqualTo(900);
        ledger.assertInvariantsHold();
    }

    @Test
    void retryingPartOfATransactionIsAMistake() {
        assertThatIllegalStateException().isThrownBy(
                () -> inTransaction.execute(status -> retry.run(() -> "part")));
    }

    /** Waits until PostgreSQL reports a session waiting for a row that another one has changed. */
    private void awaitBlockedTransfer(CountDownLatch started) {
        try {
            started.await();
            while (jdbc.queryForObject("""
                    select count(*) from pg_stat_activity
                    where datname = current_database() and wait_event_type = 'Lock'""", Long.class) == 0) {
                Thread.sleep(10);
            }
        } catch (InterruptedException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
