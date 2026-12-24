package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Many transfers at once. Any error other than "insufficient funds" (such as a deadlock) fails the
 * test. The million-transfer version of this comes in build step 11.
 */
@IntegrationTest
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ConcurrentTransferIT {

    @Autowired
    TransferService transfers;

    @Autowired
    LedgerFixture ledger;

    @Test
    void theSameMoneyCannotBeSpentTwice() throws Exception {
        UUID from = ledger.accountWith(1_000);
        UUID to = ledger.accountWith(0);

        int succeeded = runAtOnce(50, 1, (thread, i) -> transfer(from, to, 100));

        assertThat(succeeded).isEqualTo(10);
        assertThat(ledger.balance(from)).isZero();
        assertThat(ledger.balance(to)).isEqualTo(1_000);
        ledger.assertInvariantsHold();
    }

    @Test
    void oppositeTransfersDoNotDeadlock() throws Exception {
        UUID a = ledger.accountWith(1_000_000);
        UUID b = ledger.accountWith(1_000_000);

        int succeeded = runAtOnce(16, 50, (thread, i) ->
                thread % 2 == 0 ? transfer(a, b, 10) : transfer(b, a, 10));

        assertThat(succeeded).isEqualTo(16 * 50);
        assertThat(ledger.balance(a)).isEqualTo(1_000_000);
        assertThat(ledger.balance(b)).isEqualTo(1_000_000);
        ledger.assertInvariantsHold();
    }

    @Test
    void randomTransfersNeverCreateOrLoseMoney() throws Exception {
        List<UUID> accounts = IntStream.range(0, 10).mapToObj(i -> ledger.accountWith(1_000)).toList();
        long seed = System.nanoTime();
        System.out.println("randomTransfersNeverCreateOrLoseMoney seed: " + seed);

        int succeeded = runAtOnce(64, 50, (thread, i) -> {
            Random random = new Random(seed + thread * 1_000L + i);
            int from = random.nextInt(10);
            int to = (from + 1 + random.nextInt(9)) % 10;
            return transfer(accounts.get(from), accounts.get(to), 1 + random.nextInt(500));
        });

        assertThat(succeeded).isPositive();
        assertThat(accounts.stream().mapToLong(ledger::balance).sum()).isEqualTo(10_000);
        ledger.assertInvariantsHold();
    }

    /** One account takes part in 90% of the transfers, the worst case for either strategy. */
    @Test
    void aHotAccountStaysCorrect() throws Exception {
        UUID hot = ledger.accountWith(100_000);
        List<UUID> others = IntStream.range(0, 10).mapToObj(i -> ledger.accountWith(100_000)).toList();

        int succeeded = runAtOnce(32, 20, (thread, i) -> {
            UUID other = others.get(thread % 10);
            if (i % 10 == 0) {
                return transfer(other, others.get((thread + 1) % 10), 7);
            }
            return thread % 2 == 0 ? transfer(hot, other, 5) : transfer(other, hot, 3);
        });

        assertThat(succeeded).isEqualTo(32 * 20);
        assertThat(ledger.balance(hot)).isEqualTo(100_000 + 16 * 18 * (3 - 5));
        ledger.assertInvariantsHold();
    }

    private boolean transfer(UUID from, UUID to, long amount) {
        try {
            ledger.settle(() -> transfers.transfer(ledger.customer.client(), from, to, amount, null));
            return true;
        } catch (LedgerException exception) {
            assertThat(exception.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
            return false;
        }
    }

    private interface Attempt {
        boolean run(int thread, int iteration);
    }

    /** Releases all threads together and returns how many attempts succeeded. */
    private static int runAtOnce(int threads, int perThread, Attempt attempt) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> running = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int thread = t;
                running.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        if (attempt.run(thread, i)) {
                            succeeded.incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : running) {
                future.get();
            }
        }
        return succeeded.get();
    }
}
