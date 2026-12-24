package com.sakshigautam.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import com.sakshigautam.ledger.IntegrationTest;
import com.sakshigautam.ledger.LedgerFixture;
import com.sakshigautam.ledger.common.ConflictRetry;
import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.LedgerProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * A million transfers between random accounts from 64 threads. It takes minutes, so its name keeps it
 * out of the normal test run; start it with {@code ./mvnw verify -Pstress}. For a shorter try, add
 * {@code -Dstress.transfers=20000}.
 *
 * <p>Balances start low, so many attempts are refused; those must leave no trace. Any error other than
 * a refusal, such as a deadlock, fails the test.
 */
@IntegrationTest
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=64")   // one connection per thread
class TransferStress {

    private static final long TRANSFERS = Long.getLong("stress.transfers", 1_000_000);
    private static final int ACCOUNTS = 1_000;
    private static final int THREADS = 64;
    private static final long START_PAISE = 2_000;
    private static final int MAX_PAISE = 1_000;

    @Autowired
    TransferService transfers;

    @Autowired
    ConflictRetry retry;

    @Autowired
    LedgerFixture ledger;

    @Autowired
    LedgerProperties settings;

    private final AtomicLong started = new AtomicLong();
    private final AtomicLong committed = new AtomicLong();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong gaveUp = new AtomicLong();
    private final AtomicBoolean failed = new AtomicBoolean();

    @Test
    void aMillionTransfersNeitherLoseNorCreateMoney() throws Exception {
        List<UUID> accounts = IntStream.range(0, ACCOUNTS).mapToObj(i -> ledger.accountWith(START_PAISE)).toList();
        long transactionsBefore = ledger.count("transactions");
        long entriesBefore = ledger.count("entries");
        long eventsBefore = ledger.count("outbox_events");
        long seed = System.nanoTime();
        System.out.printf("Stress test, %s locking: %,d transfers, seed %d%n", settings.lockingStrategy(), TRANSFERS, seed);

        long start = System.nanoTime();
        long[] expected = new long[ACCOUNTS];
        java.util.Arrays.fill(expected, START_PAISE);
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            List<Future<long[]>> running = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                Random random = new Random(seed + t);
                running.add(pool.submit(() -> work(accounts, random)));
            }
            for (Future<long[]> worker : running) {
                long[] change = worker.get();
                for (int i = 0; i < ACCOUNTS; i++) {
                    expected[i] += change[i];
                }
            }
        }
        double seconds = Duration.ofNanos(System.nanoTime() - start).toMillis() / 1_000.0;

        // Drift: the balances the threads worked out for themselves, against those in the database.
        List<Integer> wrong = IntStream.range(0, ACCOUNTS)
                .filter(i -> ledger.balance(accounts.get(i)) != expected[i]).boxed().toList();
        long total = accounts.stream().mapToLong(ledger::balance).sum();
        System.out.printf("%s locking: %,d transfers in %.0f s (%.0f per second), %,d refused for lack of money, "
                        + "%,d sent again after CONCURRENT_UPDATE, drift %d paise, %d wrong balances%n",
                settings.lockingStrategy(), committed.get(), seconds, committed.get() / seconds, refused.get(),
                gaveUp.get(), total - ACCOUNTS * START_PAISE, wrong.size());

        assertThat(committed).hasValue(TRANSFERS);
        assertThat(wrong).isEmpty();
        assertThat(total).isEqualTo(ACCOUNTS * START_PAISE);
        assertThat(ledger.count("transactions") - transactionsBefore).isEqualTo(TRANSFERS);
        assertThat(ledger.count("entries") - entriesBefore).isEqualTo(2 * TRANSFERS);
        assertThat(ledger.count("outbox_events") - eventsBefore).isEqualTo(TRANSFERS);
        ledger.assertInvariantsHold();
    }

    /** Returns how much this thread's transfers changed each account. */
    private long[] work(List<UUID> accounts, Random random) {
        long[] change = new long[ACCOUNTS];
        try {
            while (!failed.get() && started.incrementAndGet() <= TRANSFERS) {
                boolean done = false;
                while (!done && !failed.get()) {   // a refused transfer is replaced by another random one
                    int from = random.nextInt(ACCOUNTS);
                    int to = (from + 1 + random.nextInt(ACCOUNTS - 1)) % ACCOUNTS;
                    long amount = 1 + random.nextInt(MAX_PAISE);
                    done = transfer(accounts.get(from), accounts.get(to), amount);
                    if (done) {
                        change[from] -= amount;
                        change[to] += amount;
                    }
                }
                long count = done ? committed.incrementAndGet() : 0;
                if (count > 0 && count % 100_000 == 0) {
                    System.out.printf("  %,d transfers done%n", count);
                }
            }
            return change;
        } catch (RuntimeException | Error failure) {
            failed.set(true);   // stops the other threads
            throw failure;
        }
    }

    private boolean transfer(UUID from, UUID to, long amount) {
        while (true) {
            try {
                retry.run(() -> transfers.transfer(ledger.customer.client(), from, to, amount, null));
                return true;
            } catch (LedgerException exception) {
                if (exception.code() == ErrorCode.INSUFFICIENT_FUNDS) {
                    refused.incrementAndGet();
                    return false;
                }
                if (exception.code() != ErrorCode.CONCURRENT_UPDATE) {
                    throw exception;
                }
                gaveUp.incrementAndGet();
            }
        }
    }
}
