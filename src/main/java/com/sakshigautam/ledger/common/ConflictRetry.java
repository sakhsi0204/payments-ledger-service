package com.sakshigautam.ledger.common;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs a whole database transaction again when optimistic locking finds a conflict. It must wrap the
 * outermost transaction: a failed one can't be continued, only repeated. With row locking there are
 * no conflicts to repeat, so the work runs once.
 */
@Component
public class ConflictRetry {

    private static final int MAX_RETRIES = 3;
    private static final int FIRST_PAUSE_MILLIS = 10;
    private static final String UNIQUE_VIOLATION = "23505";

    private final boolean optimistic;
    private final Counter retries;

    ConflictRetry(LedgerProperties settings, MeterRegistry metrics) {
        this.retries = Counter.builder("ledger.lock.retries")
                .description("Transactions tried again after a locking conflict").register(metrics);
        this.optimistic = settings.lockingStrategy() == LockingStrategy.OPTIMISTIC;
    }

    /** @throws LedgerException with CONCURRENT_UPDATE if the last retry conflicts too; nothing was saved */
    public <T> T run(Supplier<T> transaction) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Retry the outermost transaction, not a part of it");
        }
        if (!optimistic) {
            return transaction.get();
        }
        for (int retry = 1; ; retry++) {
            try {
                return transaction.get();
            } catch (OptimisticLockingFailureException conflict) {
                if (retry > MAX_RETRIES) {
                    throw new LedgerException(ErrorCode.CONCURRENT_UPDATE,
                            "The account is being changed by other requests; send the same request again");
                }
            } catch (DataIntegrityViolationException conflict) {
                // Two copies of a one-time action, such as reversing a transfer, can meet at its unique
                // index before the version check. The next try sees the winner and gives a clear answer.
                if (retry > MAX_RETRIES || !isUniqueViolation(conflict)) {
                    throw conflict;
                }
            }
            retries.increment();
            pause(retry);
        }
    }

    private static boolean isUniqueViolation(DataIntegrityViolationException exception) {
        return NestedExceptionUtils.getMostSpecificCause(exception) instanceof SQLException cause
                && UNIQUE_VIOLATION.equals(cause.getSQLState());
    }

    /** At most 10, 20, then 40 ms. The length is random, so the same requests don't meet again. */
    private static void pause(int retry) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(FIRST_PAUSE_MILLIS << (retry - 1)) + 1L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped while waiting to retry", exception);
        }
    }
}
