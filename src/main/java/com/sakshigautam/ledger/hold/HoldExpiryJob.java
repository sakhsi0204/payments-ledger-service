package com.sakshigautam.ledger.hold;

import com.sakshigautam.ledger.common.ConflictRetry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Releases expired holds every minute, starting when the app starts, so holds that expired while it
 * was down are caught up. Safe to run on several servers: each hold is checked again under its lock.
 */
@Component
class HoldExpiryJob {

    private static final int BATCH = 1_000;
    private static final Logger log = LoggerFactory.getLogger(HoldExpiryJob.class);

    private final HoldService holds;
    private final ConflictRetry retry;

    HoldExpiryJob(HoldService holds, ConflictRetry retry) {
        this.holds = holds;
        this.retry = retry;
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    void releaseExpired() {
        List<UUID> due = holds.findDue(BATCH);
        int failed = 0;
        for (UUID id : due) {
            try {
                // Each in its own transaction, so one failure doesn't stop the rest.
                retry.run(() -> {
                    holds.expire(id);
                    return null;
                });
            } catch (RuntimeException exception) {
                failed++;
                log.error("Could not release expired hold {}; the next run will try again", id, exception);
            }
        }
        if (!due.isEmpty()) {
            log.info("Released {} expired holds, {} failed", due.size() - failed, failed);
        }
    }
}
